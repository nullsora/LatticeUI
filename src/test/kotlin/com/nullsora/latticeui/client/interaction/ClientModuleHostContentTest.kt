package com.nullsora.latticeui.client.interaction
import com.nullsora.latticeui.client.actions.HostActionQueue
import com.nullsora.latticeui.client.extensions.ClientModuleDispatcher
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.ModuleRenderTarget
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.extensions.ClientModuleContent

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.api.commands.CommandCodecs
import com.nullsora.latticeui.api.commands.CommandDefinition
import com.nullsora.latticeui.api.commands.CommandRejection
import com.nullsora.latticeui.api.client.commands.CommandSubmission
import com.nullsora.latticeui.client.rendering.UiLayers
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import com.nullsora.latticeui.layout.*
import net.minecraft.client.gui.GuiGraphics
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import org.lwjgl.glfw.GLFW
import com.nullsora.latticeui.client.host.SharedOverlayHostRouting
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.host.openTitleProperties

class ClientModuleHostContentTest {
    @TempDir lateinit var directory: Path

    @TestFactory fun `title editor fences consumed key repeats until the matching physical release`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                register(ModuleDefinition("trace:title", "trace.title", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
                    listOf(DisplayVariant("fixed", "trace.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
            }.freeze()
            val session = LayoutSession(kind, registry.types).also { it.resize(801, 601) }
            val id = requireNotNull(session.addModule(registry.types.single())).instanceId
            val panel = ManagementPanel(session, {}, {})
            val drop = GLFW.GLFW_KEY_Q
            val esc = GLFW.GLFW_KEY_ESCAPE
            try {
                panel.openTitleProperties(session, id, 801, 601)
                assertTrue(panel.routeKey(drop, 16, 0, closeKey = false))
                assertTrue(panel.routeKey(esc, 1, 0, closeKey = true))
                assertEquals(LayoutMode.USE, session.mode)
                assertTrue(panel.routeKey(esc, 1, 0, closeKey = true), "held Esc must not close the native screen")
                assertTrue(panel.routeKey(drop, 16, 0, closeKey = false), "held drop must not reach the native inventory")
                assertTrue(ClientModuleInputRetirement.consumeKeyRelease(esc, 1))
                assertTrue(ClientModuleInputRetirement.consumeKeyRelease(drop, 16))
                assertFalse(panel.routeKey(esc, 1, 0, closeKey = true))
                assertFalse(panel.routeKey(drop, 16, 0, closeKey = false))
            } finally {
                panel.close()
                session.close()
                ClientModuleInputRetirement.clear()
            }
        } }

    @TestFactory fun `a second button cannot replace the original overlay press or its release`() =
        listOf(listOf(0, 1), listOf(1, 0)).map { order -> DynamicTest.dynamicTest("release $order") {
            var gear: Int? = 0
            try {
                ClientModuleInputRetirement.newMousePress(0)
                ClientModuleInputRetirement.newMousePress(1)
                assertTrue(ClientModuleInputRetirement.keepMouseCapture(gear, 1))
                for (button in order) {
                    val fenced = ClientModuleInputRetirement.consumeMouseRelease(button)
                    assertEquals(button == 1, fenced)
                    if (!fenced && gear == button) gear = null
                }
                assertNull(gear, "the gear release must reach the original capture in either order")
                assertFalse(ClientModuleInputRetirement.keepMouseCapture(gear, 1))
            } finally {
                ClientModuleInputRetirement.clear()
            }
        } }

    /** Paired seam traces, not constructed/woven Minecraft Screens. Bytecode contracts below
     * independently pin the actual adapter entries that use these seams. */
    @TestFactory fun `Pre only and shared routing traces preserve higher waiting close and invalid capture release`() =
        listOf(false, true).map { shared -> DynamicTest.dynamicTest(if (shared) "shared routing" else "Pre-only backpack") {
            val trace = mutableListOf<String>()
            val definitions = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                register(ModuleDefinition("trace:input", "trace.input", LayoutKind.entries.toSet(), InstancePolicy.SINGLE,
                    listOf(DisplayVariant("fixed", "trace.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
            }.freeze()
            val clients = ClientModuleRegistry.Builder(definitions).apply {
                register("trace:input", ClientModuleFactory { object : ClientModule {
                    override fun render(frame: ModuleRenderFrame) {}
                    override fun input(event: ModuleInput): ModuleInputReply {
                        if (event is ModuleInput.PointerPressed) trace += "provider:press"
                        if (event is ModuleInput.PointerReleased) trace += "provider:release"
                        return ModuleInputReply(focus = ModuleFocusRequest.TEXT, capturePointer = event is ModuleInput.PointerPressed)
                    }
                } })
            }.freeze()
            val session = LayoutSession(LayoutKind.BACKPACK, definitions.types).also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            requireNotNull(session.addModule(definitions.types.single())); session.setMode(LayoutMode.USE)
            val bounds = requireNotNull(session.visibleModuleViews.single().contentBounds)
            val x = bounds.left + 2; val y = bounds.top + 2
            var waiting = false; var higher = false; var shape = true; var gesture = false
            val nativePress = NativePointerPress()
            val content = ClientModuleHostContent(session, LayoutKind.BACKPACK, definitions, clients, null,
                { _, _ -> error("input trace cannot acquire stock") }, { true }, { true }, { !waiting },
                { gesture || nativePress.button != null },
                { _, _ -> if (higher) UiSurface.POPUP else UiSurface.MODULE }, pointerModifiers = { 0 })
            val routing = SharedOverlayHostRouting({ SharedOverlayHostRouting.Context(true, shape, false, false) }, { trace += "retire" })
            fun boundary(input: () -> Boolean): Boolean = if (shared) routing.preInput(overlay = input) else input()
            fun press(): Boolean {
                val consumed = boundary { content.press(x, y, 0) { trace += "higher"; higher } }
                if (consumed) trace += "clear native focus" else trace += if (shared) "same event native fallback" else "leave Pre unclaimed"
                return consumed
            }
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                higher = true; assertTrue(press())
                assertEquals(listOf("higher", "clear native focus"), trace)
                trace.clear(); higher = false; gesture = true; assertFalse(press())
                assertEquals(listOf("higher", if (shared) "same event native fallback" else "leave Pre unclaimed"), trace)
                trace.clear(); gesture = false
                assertFalse(boundary { content.key(66, 48, 0, x, y, false, {}, false, externalTextFocus = true) { false } },
                    "A native text editor can own the key even without Screen.focused; hovering a module does not transfer focus")
                assertTrue(press())
                assertEquals(listOf("higher", "provider:press", "clear native focus"), trace)
                assertTrue(boundary { content.character('b', 0, externalTextFocus = true) { false } }, "Explicit module text focus still owns typing")
                trace.clear(); content.geometryChanged()
                assertTrue(boundary { content.release(x, y, 0) { trace += "higher release"; false } })
                assertTrue(trace.isEmpty(), "invalid capture consumes its release before higher/native/provider callbacks")
                waiting = true
                val fifo = HostActionQueue<Unit>({ 3 }, {}, {})
                fifo.bind(11, stockRequired = false)
                fifo.submit(Unit)
                nativePress.begin(0)
                var nativeReleaseCount = 0
                val consumed = boundary {
                    content.release(x, y, 0, nativeOwnsRelease = nativePress.awaitingRelease(0)) { false }
                }
                if (!consumed) {
                    val settle = nativePress.release(0)
                    fifo.nativeCallback { nativeReleaseCount++; settle(); true }
                }
                assertEquals(0, nativeReleaseCount)
                assertTrue(nativePress.button == 0 && !nativePress.awaitingRelease(0), "the first physical release is already queued")
                assertTrue(press(), "a second physical press is blocked while that release settles")
                assertTrue(fifo.receive(HostActionQueue.Receipt(11, 1, 1, 3, 0)) {})
                assertEquals(1, nativeReleaseCount,
                    "The real native press's release survives the extension gate and settles once after stock")
                assertFalse(fifo.busy)
                trace.clear()
                waiting = false
                assertTrue(boundary { content.release(x, y, 0) { trace += "native release"; false } },
                    "a blocked press cannot fall through on release after settlement")
                assertTrue(trace.isEmpty())
                waiting = true
                assertTrue(boundary { content.key(69, 18, 0, x, y, true, { trace += "safe Close" }, true) {
                    trace += "higher key"; true
                } })
                assertEquals(listOf("safe Close"), trace, "waiting Close outranks text/native focus and higher navigation")
                if (shared) {
                    trace.clear(); shape = false
                    assertFalse(press())
                    assertEquals(listOf("retire", "same event native fallback"), trace)
                }
            } finally { content.close(); session.close(); ClientModuleInputRetirement.clear() }
        } }

    @TestFactory fun `unchanged geometry notifies a live unfocused capture after revoking input without authorizing notification work`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val draft = StringSetting("draft", "saved", 64, SettingSharing.SHARED_DISPLAY)
            val common = ModuleRegistry.Builder(includeBuiltIns = false)
            common.register(ModuleDefinition("independent:unfocused", "independent.unfocused", LayoutKind.entries.toSet(),
                InstancePolicy.SINGLE, listOf(DisplayVariant("fixed", "independent.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))),
                settings = SettingsSchema(1, listOf(draft))))
            val definitions = common.freeze()
            val command = CommandDefinition("independent:cancel_probe", "independent:unfocused", 1,
                CommandCodecs.boolean, CommandCodecs.boolean, LayoutKind.entries.toSet())
            lateinit var context: ModuleClientContext
            lateinit var content: ClientModuleHostContent
            var pressed = false
            var held = false
            var created = 0
            var closed = 0
            var ordinaryCapturesCancelled = 0
            var commandPorts = 0
            var nativePages = 0
            var reenter = true
            var resizeDuringPress = false
            var failNotification = false
            val events = mutableListOf<ModuleInput>()
            val notifications = mutableListOf<ModuleInvalidation>()
            val saves = mutableListOf<SettingsCommitResult>()
            val submissions = mutableListOf<CommandSubmission>()
            val openings = mutableListOf<PageOpenResult>()
            val contentChanges = mutableListOf<Boolean>()
            val clients = ClientModuleRegistry.Builder(definitions).apply {
                register("independent:unfocused", ClientModuleFactory { supplied ->
                    context = supplied
                    created++
                    object : ClientModule {
                        override fun render(frame: ModuleRenderFrame) {}
                        override fun input(event: ModuleInput): ModuleInputReply {
                            events += event
                            if (event is ModuleInput.PointerPressed) {
                                pressed = true
                                if (resizeDuringPress) content.geometryChanged()
                                return ModuleInputReply(capturePointer = true) // KEEP: this module never requests focus.
                            }
                            if (event is ModuleInput.KeyPressed) held = true
                            return ModuleInputReply()
                        }
                        override fun pointerCaptureCancelled() {
                            ordinaryCapturesCancelled++
                            pressed = false
                        }
                        override fun invalidated(reason: ModuleInvalidation) {
                            if (reason != ModuleInvalidation.GEOMETRY_CHANGED && reason != ModuleInvalidation.INPUT_CANCELLED) return
                            notifications += reason
                            pressed = false
                            held = false
                            val settings = requireNotNull(context.settings.snapshot())
                            saves += context.settings.submit(settings.revision, 1, mapOf("draft" to "stale draft"))
                            context.commands.availability(command) // Must not schedule a later command-catalog query either.
                            submissions += context.commands.submit(command, true) { error("notification cannot issue commands") }
                            openings += context.openNativePage(Runnable { error("notification cannot open a native page") })
                            contentChanges += context.invalidateContent()
                            if (reenter) { reenter = false; content.geometryChanged() }
                            if (failNotification) error("fixture cancellation callback failed")
                        }
                        override fun close() { closed++ }
                    }
                })
            }.freeze()
            val store = LayoutStore(directory.resolve("unfocused-${kind.fileId}"), registry = definitions)
            val session = store.open(LayoutEnvironment.singleplayer(directory.resolve("world")), kind)
                .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            val module = requireNotNull(session.addModule(definitions.types.single()))
            assertTrue(session.setAnchor(module.instanceId, LayoutAnchor.TOP_LEFT))
            assertTrue(store.saveEdit(session))
            session.setMode(LayoutMode.USE)
            content = ClientModuleHostContent(session, kind, definitions, clients, store,
                { _, _ -> commandPorts++; error("cancel notifications must not acquire a command port") },
                { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE },
                nativePage = { nativePages++; it.run(); PageOpenResult.NotOpened })
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                val generation = context.generation
                val revision = requireNotNull(context.settings.snapshot()).revision
                val bounds = requireNotNull(session.visibleModuleViews.single().contentBounds)
                assertTrue(content.press(bounds.left + 2, bounds.top + 3, 0) { false })
                assertTrue(content.key(65, 30, 0, bounds.left + 2, bounds.top + 3, false, {}, false) { false })
                assertTrue(pressed && held)
                assertEquals(ModuleFocus.NONE, requireNotNull(context.snapshot()).focus)

                content.geometryChanged()
                session.resize(900, 700)
                assertEquals(bounds, session.visibleModuleViews.single().contentBounds)
                assertFalse(pressed, "An unfocused capture must receive cancellation even when resize preserves its bounds")
                assertFalse(held)
                assertEquals(listOf(ModuleInvalidation.GEOMETRY_CHANGED), notifications,
                    "Reentrant native geometry cancellation must not recursively notify the same instance")
                assertTrue(events.filterIsInstance<ModuleInput.FocusChanged>().isEmpty(), "NONE focus must not invent an ordinary loss or commit")
                val cancelled = events.toList()
                assertFalse(content.drag(bounds.right + 5, bounds.bottom + 5, 0, 1.0, 1.0) { false })
                assertTrue(content.key(65, 30, 0, bounds.left + 2, bounds.top + 3, false, {}, false) { false })
                assertTrue(content.release(bounds.left + 2, bounds.top + 3, 0) { false })
                assertTrue(content.keyRelease(65, 30, 0))
                assertEquals(cancelled, events, "Retired releases and held repeats cannot replay the old press")

                content.geometryChanged()
                content.geometryChanged() // Native init/resize may both report the same boundary.
                val notified = notifications.size
                repeat(3) {
                    content.render(object : ModuleRenderTarget {
                        override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                        override fun tooltip(draw: (() -> GuiGraphics) -> Unit) {}
                    }, bounds.left + 2, bounds.top + 3, 0f)
                }
                assertEquals(notified, notifications.size, "Ordinary renders must not repeatedly invalidate cached provider results")
                ClientModuleDispatcher.tick(listOf(content.runtime))
                assertEquals(0, commandPorts, "Notification availability reads must not enqueue later queries")
                assertEquals(1, created)
                assertEquals(0, closed)
                assertEquals(generation, context.generation)

                resizeDuringPress = true
                reenter = true
                assertTrue(content.press(bounds.left + 2, bounds.top + 3, 0) { false })
                assertFalse(pressed, "Cancellation inside a real input callback must revoke that callback's authority before notifying")
                assertFalse(content.drag(bounds.right + 5, bounds.bottom + 5, 0, 1.0, 1.0) { false }, "The old reply cannot restore capture")
                assertTrue(content.release(bounds.left + 2, bounds.top + 3, 0) { false })
                assertTrue(saves.isNotEmpty() && saves.all { it == SettingsCommitResult.Rejected(SettingsError(SettingsFailure.READ_ONLY)) })
                assertTrue(submissions.all { it == CommandSubmission.LocalRejected(CommandRejection.UNAUTHORIZED) })
                assertTrue(openings.all { it == PageOpenResult.Rejected(PageOpenRejection.NOT_USER_INPUT) })
                assertTrue(contentChanges.all { !it }, "Cancellation notifications cannot recursively invalidate content and trigger work")
                assertEquals(revision, requireNotNull(context.settings.snapshot()).revision)
                assertEquals("saved", requireNotNull(context.settings.snapshot()).settings[draft])
                assertEquals(0, nativePages)
                assertEquals(ModuleFocus.NONE, requireNotNull(context.snapshot()).focus)

                resizeDuringPress = false
                assertTrue(content.press(bounds.left + 2, bounds.top + 3, 0) { false })
                val ordinaryCancellation = notifications.size
                assertTrue(content.release(bounds.left + 2, bounds.top + 3, 0, higherCapture = true) { false })
                assertFalse(pressed, "When a higher surface cancels the capture, an unfocused module must not retain its drag")
                assertEquals(1, ordinaryCapturesCancelled)
                assertEquals(ordinaryCancellation, notifications.size, "Capture cleanup is not content invalidation")

                failNotification = true
                assertDoesNotThrow { content.geometryChanged() }
                assertEquals(1, closed, "A faulty cancellation callback is isolated by the existing provider boundary")
                assertNull(context.snapshot())
                assertDoesNotThrow { content.geometryChanged(); ClientModuleDispatcher.tick(listOf(content.runtime)) }
                assertEquals(1, created, "A failed callback must not recreate its unchanged instance lifetime")
                assertEquals(1, closed)
            } finally { content.close(); session.close(); ClientModuleInputRetirement.clear() }
        } }

    @TestFactory fun `host pointer adapter preserves current native modifier masks for all four pointer events`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val common = ModuleRegistry.Builder(includeBuiltIns = false)
            common.register(ModuleDefinition("independent:modifiers", "independent.modifiers", LayoutKind.entries.toSet(),
                InstancePolicy.SINGLE, listOf(DisplayVariant("fixed", "independent.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
            val definitions = common.freeze()
            val events = mutableListOf<ModuleInput>()
            val clients = ClientModuleRegistry.Builder(definitions).apply {
                register("independent:modifiers", ClientModuleFactory { object : ClientModule {
                    override fun render(frame: ModuleRenderFrame) {}
                    override fun input(event: ModuleInput): ModuleInputReply {
                        events += event
                        return ModuleInputReply(capturePointer = event is ModuleInput.PointerPressed)
                    }
                } })
            }.freeze()
            val store = LayoutStore(directory.resolve("modifiers-${kind.fileId}"), registry = definitions)
            val session = store.open(LayoutEnvironment.singleplayer(directory.resolve("world")), kind)
                .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            requireNotNull(session.addModule(definitions.types.single()))
            assertTrue(store.saveEdit(session))
            session.setMode(LayoutMode.USE)
            var mask = GLFW.GLFW_MOD_SHIFT or GLFW.GLFW_MOD_CONTROL
            var samples = 0
            val content = ClientModuleHostContent(session, kind, definitions, clients, store,
                { _, _ -> error("pointer modifiers confer no inventory authority") }, { true }, { true }, { true }, { false },
                { _, _ -> UiSurface.MODULE }, pointerModifiers = { samples++; mask })
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                val bounds = requireNotNull(session.visibleModuleViews.single().contentBounds)
                assertTrue(content.press(bounds.left + 2, bounds.top + 3, 0) { false })
                mask = GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER
                assertTrue(content.drag(bounds.left + 3, bounds.top + 4, 0, 1.0, 1.0) { false })
                mask = GLFW.GLFW_MOD_SHIFT or GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER
                assertTrue(content.release(bounds.left + 3, bounds.top + 4, 0) { false })
                mask = GLFW.GLFW_MOD_CONTROL or GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER
                assertTrue(content.scroll(bounds.left + 3, bounds.top + 4, 0.5, -1.5) { false })
                assertEquals(listOf(
                    ModuleInput.PointerPressed(2.0, 3.0, 0, GLFW.GLFW_MOD_SHIFT or GLFW.GLFW_MOD_CONTROL),
                    ModuleInput.PointerDragged(3.0, 4.0, 0, 1.0, 1.0, GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER),
                    ModuleInput.PointerReleased(3.0, 4.0, 0, GLFW.GLFW_MOD_SHIFT or GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER),
                    ModuleInput.Scrolled(3.0, 4.0, 0.5, -1.5, GLFW.GLFW_MOD_CONTROL or GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER),
                ), events, "Both real hosts must preserve the event-time modifier mask through the shared adapter")
                assertEquals(4, samples, "Each pointer event samples once, not once per frame or at press time only")
                // Exercise the production native decoder without a window/GLFW context.
                for ((key, expected) in listOf(
                    GLFW.GLFW_KEY_LEFT_SHIFT to GLFW.GLFW_MOD_SHIFT, GLFW.GLFW_KEY_RIGHT_SHIFT to GLFW.GLFW_MOD_SHIFT,
                    GLFW.GLFW_KEY_LEFT_CONTROL to GLFW.GLFW_MOD_CONTROL, GLFW.GLFW_KEY_RIGHT_CONTROL to GLFW.GLFW_MOD_CONTROL,
                    GLFW.GLFW_KEY_LEFT_ALT to GLFW.GLFW_MOD_ALT, GLFW.GLFW_KEY_RIGHT_ALT to GLFW.GLFW_MOD_ALT,
                    GLFW.GLFW_KEY_LEFT_SUPER to GLFW.GLFW_MOD_SUPER, GLFW.GLFW_KEY_RIGHT_SUPER to GLFW.GLFW_MOD_SUPER,
                )) assertEquals(expected, ClientPointerModifiers.sample { it == key })
                val held = setOf(GLFW.GLFW_KEY_RIGHT_SHIFT, GLFW.GLFW_KEY_LEFT_CONTROL, GLFW.GLFW_KEY_RIGHT_ALT, GLFW.GLFW_KEY_LEFT_SUPER)
                assertEquals(GLFW.GLFW_MOD_SHIFT or GLFW.GLFW_MOD_CONTROL or GLFW.GLFW_MOD_ALT or GLFW.GLFW_MOD_SUPER,
                    ClientPointerModifiers.sample(held::contains))
                assertEquals(0, ClientPointerModifiers.sample { false })
            } finally { content.close(); session.close(); ClientModuleInputRetirement.clear() }
        } }

    @TestFactory fun `host resize cancels text capture held input and tooltip even when top left module bounds stay unchanged`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val common = ModuleRegistry.Builder(includeBuiltIns = false)
            common.register(ModuleDefinition("independent:resize", "independent.resize", LayoutKind.entries.toSet(),
                InstancePolicy.SINGLE, listOf(DisplayVariant("fixed", "independent.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
            val definitions = common.freeze()
            var created = 0
            var closed = 0
            lateinit var context: ModuleClientContext
            val events = mutableListOf<ModuleInput>()
            val clients = ClientModuleRegistry.Builder(definitions).apply {
                register("independent:resize", ClientModuleFactory { supplied ->
                    context = supplied
                    created++
                    object : ClientModule {
                        override fun render(frame: ModuleRenderFrame) { frame.tooltip { error("no GPU tooltip in this fixture") } }
                        override fun input(event: ModuleInput): ModuleInputReply {
                            events += event
                            return if (event is ModuleInput.PointerPressed)
                                ModuleInputReply(focus = ModuleFocusRequest.TEXT, capturePointer = true) else ModuleInputReply()
                        }
                        override fun close() { closed++ }
                    }
                })
            }.freeze()
            val store = LayoutStore(directory.resolve("resize-${kind.fileId}"), registry = definitions)
            val session = store.open(LayoutEnvironment.singleplayer(directory.resolve("world")), kind)
                .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            val module = requireNotNull(session.addModule(definitions.types.single()))
            assertTrue(session.setAnchor(module.instanceId, LayoutAnchor.TOP_LEFT))
            assertTrue(store.saveEdit(session))
            session.setMode(LayoutMode.USE)
            val content = ClientModuleHostContent(session, kind, definitions, clients, store,
                { _, _ -> error("resize does not acquire inventory authority") }, { true }, { true }, { true }, { false }, { _, _ -> UiSurface.MODULE })
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                val generation = context.generation
                val bounds = requireNotNull(session.visibleModuleViews.single().contentBounds)
                assertTrue(content.press(bounds.left + 2, bounds.top + 3, 0) { false })
                assertEquals(ModuleFocus.TEXT, requireNotNull(context.snapshot()).focus)
                assertTrue(content.key(65, 30, 0, bounds.left + 2, bounds.top + 3, false, {}, false) { false })
                var tooltips = 0
                content.render(object : ModuleRenderTarget {
                    override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU") } }
                    override fun tooltip(draw: (() -> GuiGraphics) -> Unit) { tooltips++ }
                }, bounds.left + 2, bounds.top + 3, 0f)

                // The production init/resize/geometry entry calls this before changing layout geometry.
                content.geometryChanged()
                session.resize(900, 700)
                assertEquals(bounds, session.visibleModuleViews.single().contentBounds, "This resize cannot be detected by comparing module bounds")
                assertEquals(ModuleFocus.NONE, requireNotNull(context.snapshot()).focus,
                    "Resize must cancel TEXT focus without destroying the module even when its bounds are unchanged")
                assertEquals(listOf(ModuleInput.FocusChanged(ModuleFocus.TEXT, ModuleFocusChange.ORDINARY),
                    ModuleInput.FocusChanged(ModuleFocus.NONE, ModuleFocusChange.CANCELLED)), events.filterIsInstance<ModuleInput.FocusChanged>())
                content.runtime.renderTooltips()
                assertEquals(0, tooltips, "Resize must revoke a tooltip already queued in this native frame")
                val cancelled = events.toList()
                assertFalse(content.character('x', 0) { false })
                assertFalse(content.drag(bounds.right + 5, bounds.bottom + 5, 0, 1.0, 1.0) { false })
                assertTrue(content.key(65, 30, 0, bounds.left + 2, bounds.top + 3, false, {}, false) { false }, "Held repeats are consumed, not replayed")
                assertTrue(content.release(bounds.right + 5, bounds.bottom + 5, 0) { false })
                assertTrue(content.keyRelease(65, 30, 0))
                assertFalse(content.key(69, 18, 0, bounds.left + 2, bounds.top + 3, true, {}, false) { false }, "Old text focus cannot steal the native close key")
                assertEquals(cancelled, events, "No canceled drag, character, key or matching release may reach the old target")
                ClientModuleDispatcher.tick(listOf(content.runtime))
                assertEquals(1, created)
                assertEquals(0, closed)
                assertEquals(generation, context.generation)
                assertTrue(content.press(bounds.left + 2, bounds.top + 3, 0) { false }, "Only a fresh press can reacquire focus/capture")
                assertEquals(ModuleFocus.TEXT, requireNotNull(context.snapshot()).focus)
                assertTrue(content.release(bounds.left + 2, bounds.top + 3, 0) { false })
            } finally { content.close(); session.close(); ClientModuleInputRetirement.clear() }
        } }

    @TestFactory fun `real host content adapter routes highest Pre owner before displaying persisted provider contents`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val common = ModuleRegistry.Builder(includeBuiltIns = false)
            listOf("visible", "factoryless").forEach { id -> common.register(ModuleDefinition("independent:$id", "independent.$id",
                LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("fixed", "independent.fixed", FootprintSpec.Fixed(ModuleGridSize(4, 4)))))) }
            val definitions = common.freeze()
            val clients = ClientModuleRegistry.Builder(definitions)
            var presses = 0
            var releases = 0
            val rendered = mutableListOf<ModuleClientSnapshot>()
            clients.register("independent:visible", ClientModuleFactory { _ -> object : ClientModule {
                override fun input(event: ModuleInput): ModuleInputReply {
                    if (event is ModuleInput.PointerReleased) releases++
                    if (event is ModuleInput.PointerPressed) { presses++; return ModuleInputReply(focus = ModuleFocusRequest.TEXT, capturePointer = true) }
                    return ModuleInputReply()
                }
                override fun render(frame: ModuleRenderFrame) { rendered += frame.state }
            } })
            val factories = clients.freeze()
            val store = LayoutStore(directory.resolve(kind.fileId), registry = definitions)
            val session = store.open(LayoutEnvironment.singleplayer(directory.resolve("world")), kind,
                ClientModuleContent.availableTypes(definitions, factories, kind))
                .also { it.resize(800, 600); it.setMode(LayoutMode.EDIT) }
            val visible = requireNotNull(session.addModule(requireNotNull(definitions.find("independent:visible"))))
            assertTrue(store.saveEdit(session))
            session.setMode(LayoutMode.USE)
            var covered = false
            var usable = true
            val content = ClientModuleHostContent(session, kind, definitions, factories, store,
                { _, _ -> error("read-only provider does not acquire inventory") }, { true }, { true }, { usable }, { false },
                { x, y -> UiSurfaceOrder.pointerOwner(x, y, buildList {
                    session.visibleModuleViews.forEach { it.contentBounds?.let { bounds -> add(UiSurfaceHit(UiSurface.MODULE, bounds)) } }
                    if (covered) add(UiSurfaceHit(UiSurface.MANAGEMENT, UiRect(0.0, 0.0, 800.0, 600.0)))
                }) })
            try {
                ClientModuleDispatcher.tick(listOf(content.runtime))
                val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == visible.instanceId }.contentBounds)
                assertTrue(content.press(bounds.left + 3, bounds.top + 4, 0) { covered }, "host Pre must claim external blank content")
                assertEquals(1, presses)
                var closes = 0
                assertTrue(content.key(69, 18, 0, bounds.left + 3, bounds.top + 4, true, { closes++ }, false) { false })
                assertEquals(0, closes, "text E must not close an otherwise usable host")
                covered = true
                assertTrue(content.release(bounds.left + 3, bounds.top + 4, 0) { covered })
                assertEquals(0, releases, "a new higher surface cancels the lower press rather than completing its business click")
                assertTrue(content.press(bounds.left + 3, bounds.top + 4, 0) { covered })
                assertEquals(1, presses)
                usable = false
                covered = false
                assertTrue(content.key(69, 18, 0, bounds.left + 3, bounds.top + 4, true, { closes++ }, false) { false })
                assertEquals(1, closes, "waiting close must outrank text focus and retired-repeat suppression")
                content.runtime.keyReleased(69, 18, 0)
                assertTrue(content.press(bounds.left + 3, bounds.top + 4, 0) { covered })
                assertEquals(1, presses)
                content.render(object : ModuleRenderTarget {
                    override fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit) { draw { error("no GPU in host content seam test") } }
                    override fun tooltip(draw: (() -> GuiGraphics) -> Unit) {}
                }, bounds.left + 3, bounds.top + 4, 0f)
                assertEquals(1, rendered.size, "waiting leaves read-only provider content visible")
                assertFalse(session.moduleTypes.any { it.definition.id == "independent:factoryless" })
            } finally { content.close(); session.close() }
        } }
}
