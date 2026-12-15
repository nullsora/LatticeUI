package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.session.NativePageLifecycle
import com.nullsora.latticeui.client.session.NativePageLifecycle.Departure

import com.nullsora.latticeui.api.client.PageOpenResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.client.interaction.ScreenInputRetirement
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.extensions.geometry.HostGeometryDirectory
import com.nullsora.latticeui.client.diagnostics.UiRecordingController
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.HostGeometryPublisher
import com.nullsora.latticeui.api.client.HostGuiRect
import com.nullsora.latticeui.api.client.recipe.ClientRecipeFillPrompt
import com.nullsora.latticeui.api.client.recipe.RecipeFillOverlay
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.lwjgl.glfw.GLFW

class NativePageLifecycleTest {
    @Test fun `recipe feedback releases host input immediately without waiting for the notice to expire`() = withNativeWidgetAudio {
        val client = Minecraft.getInstance()
        val previous = client.screen
        val host = object : Screen(Component.empty()) {}
        val prompt = object : ClientRecipeFillPrompt {
            override var closed = false
            override var blocksInput = true
            var choices = 0
            override fun tick(screen: Screen, ready: Boolean) = Unit
            override fun render(screen: Screen, graphics: GuiGraphics, mouseX: Int, mouseY: Int) = Unit
            override fun press(screen: Screen, mouseX: Double, mouseY: Double) { choices++; blocksInput = false }
        }
        try {
            client.screen = host
            RecipeFillOverlay.attach(prompt) { client.screen === host }
            assertTrue(RecipeFillOverlay.press(host, 1.0, 1.0, 0))
            assertFalse(RecipeFillOverlay.blocks(host))
            assertFalse(RecipeFillOverlay.press(host, 1.0, 1.0, 0))
            assertFalse(RecipeFillOverlay.key(host, GLFW.GLFW_KEY_ESCAPE))
            assertEquals(1, prompt.choices)
        } finally {
            prompt.closed = true
            RecipeFillOverlay.blocks(host)
            client.screen = previous
        }
    }

    @Test fun `accepted destination is visible during early retirement and never leaks into nested or failed removals`() {
        val parent = Any()
        val destination = Any()
        val lifecycle = NativePageLifecycle { parent }
        lifecycle.register(parent, NativePageLifecycle.ReturnTarget({ false }, { it }, {})) {
            assertSame(destination, lifecycle.removalDestination(parent))
            lifecycle.removing(parent, null) { assertNull(lifecycle.removalDestination(parent)) }
            assertSame(destination, lifecycle.removalDestination(parent))
        }
        assertThrows(IllegalStateException::class.java) {
            lifecycle.removing(parent, destination) { error("native removal failed") }
        }
        assertNull(lifecycle.removalDestination(parent))
    }

    @Test fun `mode suspension permits a fresh overlay on the same native screen without reusing the old callback`() {
        val screen = Any()
        val lifecycle = NativePageLifecycle { screen }
        val target = NativePageLifecycle.ReturnTarget<Any>({ true }, { it }, {})
        val exits = mutableListOf<Int>()
        lifecycle.register(screen, target) { exits += 1 }
        lifecycle.suspendOverlay(screen)
        assertEquals(listOf(1), exits)
        assertFalse(lifecycle.tracks(screen))
        assertTrue(lifecycle.mayAttach(screen))
        lifecycle.register(screen, target) { exits += 2 }
        lifecycle.removed(screen)
        assertEquals(listOf(1, 2), exits)
    }

    @Test fun `recipe prompt follows only its installed native return and never the next use of the same screen`() {
        for (reuseScreen in listOf(true, false)) {
            val original = Any()
            val page = Any()
            var current = original
            var valid = true
            val lifecycle = NativePageLifecycle { current }
            val target = NativePageLifecycle.ReturnTarget<Any>({ valid }, { if (reuseScreen) it else Any() }, {})
            lifecycle.register(original, target) {}
            fun open() {
                val host = current
                assertEquals(PageOpenResult.Opened, lifecycle.open(host, Runnable {
                    lifecycle.removing(host, page) {}
                    current = page
                }))
            }
            fun install(parent: Any) {
                current = (lifecycle.prepareReturn(parent) as NativePageLifecycle.ReturnDecision.Replace).screen
                assertTrue(lifecycle.installed(current))
            }
            fun attachAndBind() {
                lifecycle.register(current, target) {}
                lifecycle.qualify(current, { valid }, { accept, _ -> assertTrue(accept()) }, { error("unexpected rejection") })
            }

            open()
            current = Any()
            assertFalse(lifecycle.canReturnFrom(current, original), "a different page cannot claim this parent")
            current = page
            assertNull(lifecycle.closePage(page, original) {}, "a canceled close is not an installation")
            val first = requireNotNull(lifecycle.closePage(page, original) { install(original) })
            assertTrue(first())
            assertTrue(lifecycle.blocksInput(current), "the prompt must wait for a new binding")
            attachAndBind()
            assertTrue(first())
            assertFalse(lifecycle.blocksInput(current))
            val returned = current
            open()
            val second = requireNotNull(lifecycle.closePage(page, returned) { install(returned); attachAndBind() })
            assertFalse(first())
            assertTrue(second())
            valid = false
            assertFalse(second())
        }
    }

    @Test fun `only a valid committed native page departure preserves carried restore without changing return qualification`() {
        val parent = Any(); val page = Any()
        var current: Any? = parent
        var valid = true
        val lifecycle = NativePageLifecycle { current }
        val exits = mutableListOf<Departure>()
        var qualify: (() -> Boolean)? = null
        lateinit var target: NativePageLifecycle.ReturnTarget<Any>
        target = NativePageLifecycle.ReturnTarget({ valid }, { it }, { returned ->
            lifecycle.register(returned, target) { exits += it }
            lifecycle.qualify(returned, { valid }, { accept, _ -> qualify = accept }, { fail<Unit>("unexpected rejection") })
        })
        lifecycle.register(parent, target) { exits += it }
        assertEquals(PageOpenResult.NotOpened, lifecycle.open(parent, Runnable {}), "a canceled Opening does not reach removal")
        assertEquals(PageOpenResult.NotOpened, lifecycle.open(parent, Runnable {
            lifecycle.removing(parent, parent) { assertFalse(lifecycle.preservesMenuOnRemoval(parent)) }
        }))
        assertTrue(exits.isEmpty())
        assertTrue(lifecycle.mayAttach(parent))

        assertEquals(PageOpenResult.Opened, lifecycle.open(parent, Runnable {
            lifecycle.removing(parent, page) {
                assertTrue(lifecycle.preservesMenuOnRemoval(parent), "the client's actual Menu remains in use during the native child")
                assertFalse(lifecycle.preservesMenuOnRemoval(page))
                lifecycle.removing(page, null) {
                    assertFalse(lifecycle.preservesMenuOnRemoval(parent), "a nested ordinary removal must not borrow the scope")
                }
                assertTrue(lifecycle.preservesMenuOnRemoval(parent))
            }
            assertFalse(lifecycle.preservesMenuOnRemoval(parent), "the guard only spans the actual Screen.removed callback")
            current = page
        }))
        fun installParent() {
            val returned = lifecycle.prepareReturn(parent) as NativePageLifecycle.ReturnDecision.Replace
            current = returned.screen
            assertTrue(lifecycle.installed(returned.screen))
            assertTrue(lifecycle.blocksInput(parent))
            assertTrue(requireNotNull(qualify)())
        }
        assertEquals(listOf(Departure.NATIVE_PAGE), exits)
        installParent()

        lifecycle.removing(parent, page) { assertFalse(lifecycle.preservesMenuOnRemoval(parent)) } // Ordinary config navigation.
        current = page
        assertEquals(listOf(Departure.NATIVE_PAGE, Departure.ORDINARY), exits)
        installParent() // Existing same-parent eligibility is independent of carried restore.

        assertEquals(PageOpenResult.NotOpened, lifecycle.open(parent, Runnable {
            lifecycle.removing(parent, null) { assertFalse(lifecycle.preservesMenuOnRemoval(parent)) }
            current = null
        }), "an ordinary departure must not report a native page")
        assertEquals(Departure.ORDINARY, exits.last(), "closing the Screen is not opening a native page")
        installParent()
        lifecycle.open(parent, Runnable {
            valid = false
            lifecycle.removing(parent, page) { assertFalse(lifecycle.preservesMenuOnRemoval(parent)) }
            current = page
        })
        assertEquals(Departure.ORDINARY, exits.last(), "an invalid physical Menu cannot preserve carried restore")
        assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(parent))
    }

    @Test fun `a final death page is terminal even while the old Menu still reports valid`() {
        val parent = Any()
        val death = Any()
        var current = parent
        var departure: Departure? = null
        val lifecycle = NativePageLifecycle { current }
        lifecycle.register(parent, NativePageLifecycle.ReturnTarget({ true }, { it }, {})) { departure = it }
        assertEquals(PageOpenResult.NotOpened, lifecycle.open(parent, Runnable {
            lifecycle.removing(parent, death, terminal = true) {
                assertEquals(Departure.ORDINARY, departure)
                assertFalse(lifecycle.preservesMenuOnRemoval(parent), "continue vanilla cleanup before Health(0)")
            }
            current = death
        }))
        assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(parent),
            "a DeathScreen replacement cannot authorize an old parent while the player still appears alive")
    }

    @TestFactory fun `accept rechecks exact return ownership after reentrant validity callbacks`() =
        listOf("host target", "qualification").flatMap { callback ->
            listOf(true, false).flatMap { successor ->
                listOf(true, false).map { validResult ->
                    DynamicTest.dynamicTest("$callback validity returns $validResult after ${if (successor) "same Screen successor" else "retirement only"}") {
                        val parent = Any(); val page = Any(); var current: Any? = parent
                        val lifecycle = NativePageLifecycle { current }
                        val successes = mutableListOf<() -> Boolean>()
                        val failures = mutableListOf<() -> Unit>()
                        var rejected = 0
                        var reenter: (() -> Boolean)? = null
                        fun valid(from: String): Boolean {
                            if (from != callback) return true
                            val action = reenter ?: return true
                            // One synchronous transition; closing/installed also read target validity.
                            reenter = null
                            return action()
                        }
                        lateinit var target: NativePageLifecycle.ReturnTarget<Any>
                        target = NativePageLifecycle.ReturnTarget({ valid("host target") }, { it }, { screen ->
                            lifecycle.register(screen, target) {}
                            lifecycle.qualify(screen, { valid("qualification") }, { accept, reject ->
                                successes += accept; failures += reject
                            }, { rejected++ })
                        })
                        lifecycle.register(parent, target) {}
                        fun leave() { lifecycle.removing(parent, page) {}; current = page }
                        fun installReturn() {
                            val returned = (lifecycle.prepareReturn(parent) as NativePageLifecycle.ReturnDecision.Replace).screen
                            assertSame(parent, returned, "this regression reuses the same actual seam key")
                            current = returned
                            assertTrue(lifecycle.installed(returned))
                        }
                        lifecycle.open(parent, Runnable { leave() }); installReturn()
                        assertEquals(1, successes.size); assertTrue(lifecycle.blocksInput(parent))
                        val oldSuccess = successes.single(); val oldFailure = failures.single()
                        reenter = {
                            leave()
                            if (successor) installReturn()
                            validResult
                        }
                        val oldAccepted = oldSuccess()
                        oldFailure()
                        if (successor) {
                            val successorBlocked = lifecycle.blocksInput(parent)
                            val successorLive = lifecycle.mayAttach(parent)
                            val successorAccepted = successes.last().invoke()
                            assertAll(
                                { assertFalse(oldAccepted, "old success lost ownership inside $callback validity") },
                                { assertEquals(2, successes.size, "reentry installs and qualifies a separate successor") },
                                { assertTrue(successorBlocked, "old success/failure cannot remove the successor shield") },
                                { assertTrue(successorLive, "old rejection cannot retire the successor group") },
                                { assertEquals(0, rejected, "stale false validity/old failure must not reject the new host") },
                                { assertTrue(successorAccepted, "only the successor's own success may unblock it") },
                                { assertFalse(lifecycle.blocksInput(parent)) },
                            )
                        } else {
                            assertAll(
                                { assertFalse(oldAccepted, "retirement inside $callback validity cannot count as acceptance") },
                                { assertEquals(1, successes.size) },
                                { assertEquals(0, rejected, "stale completion cannot reject after retirement") },
                                { assertSame(page, current) },
                                { assertFalse(lifecycle.blocksInput(parent)) },
                            )
                        }
                    }
                }
            }
        }

    @Test fun `return qualification composes with physical retirement fresh publisher and held F8 without merging their lifetimes`() {
        for (replace in listOf(false, true)) {
            val parent = Any(); val page = Any(); var current: Any? = parent
            val lifecycle = NativePageLifecycle { current }
            val input = ScreenInputRetirement(lifecycle::tracks)
            val geometry = HostGeometryDirectory { current }
            val f8 = UiRecordingController<Any>(enabled = { true }) { UiPerformanceMeasurement(it, {}, enabled = { true }) { 0 } }
            val publishers = mutableListOf<HostGeometryPublisher>()
            val acceptances = mutableListOf<() -> Boolean>()
            lateinit var target: NativePageLifecycle.ReturnTarget<Any>
            target = NativePageLifecycle.ReturnTarget({ true }, { if (replace) Any() else it }, { screen ->
                lifecycle.register(screen, target) {}
                publishers += geometry.attach(screen) { current === screen }
                lifecycle.qualify(screen, { true }, { accept, _ -> acceptances += accept }, { fail<Unit>("unexpected rejection") })
            })
            lifecycle.register(parent, target) {}
            val old = geometry.attach(parent) { current === parent }
            try {
                input.installed(parent); input.mousePressed(parent, 0); input.keyPressed(parent, 65, 30)
                assertTrue(f8.arm(true)); f8.opening(parent, LayoutKind.BACKPACK)
                lifecycle.open(parent, Runnable { lifecycle.removing(parent, page) {}; current = page; input.installed(page); f8.poll(page, true, false) })
                assertTrue(ClientModuleInputRetirement.isRetiredKey(65, 30))
                val returned = (lifecycle.prepareReturn(parent) as NativePageLifecycle.ReturnDecision.Replace).screen
                current = returned; input.installed(returned); lifecycle.installed(returned)
                assertTrue(lifecycle.blocksInput(returned))
                val fresh = publishers.single()
                val areas = listOf(HostGuiRect(5.0, 6.0, 20.0, 30.0))
                fresh.publish(areas)
                old.close(); old.publish(emptyList())
                assertEquals(areas, geometry.snapshot(returned), "old publisher cannot revoke a successor on a reused Screen")
                assertTrue(acceptances.single()()); assertFalse(lifecycle.blocksInput(returned))
                assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0)); assertFalse(ClientModuleInputRetirement.consumeMouseRelease(0))
                assertTrue(ClientModuleInputRetirement.consumeKeyRelease(65, 30)); assertFalse(ClientModuleInputRetirement.consumeKeyRelease(65, 30))
                assertFalse(f8.press(), "new host qualification does not manufacture a physical F8 release")
                f8.release(); assertTrue(f8.press())
            } finally { old.close(); publishers.forEach { it.close() }; f8.reset(); input.clear(); ClientModuleInputRetirement.clear() }
        }
    }
    @Test fun `a native page that also hosts modules keeps parent ancestry without inheriting its host lifetime`() {
        val parent = Any()
        val page = Any()
        var current: Any? = parent
        var retirements = 0
        val lifecycle = NativePageLifecycle { current }
        lateinit var target: NativePageLifecycle.ReturnTarget<Any>
        target = NativePageLifecycle.ReturnTarget({ true }, { it }, { returned -> lifecycle.register(returned, target) { retirements++ } })
        lifecycle.register(parent, target) { retirements++ }
        assertEquals(PageOpenResult.Opened, lifecycle.open(parent, Runnable {
            lifecycle.removing(parent, page) {}; current = page
            // An AbstractContainerScreen page is eligible for the ordinary shared host adapter.
            lifecycle.register(page, target) { retirements++ }
            lifecycle.installed(page)
        }))
        assertEquals(1, retirements)
        val returned = lifecycle.prepareReturn(parent)
        assertTrue(returned is NativePageLifecycle.ReturnDecision.Replace, "a nested native host is not an unrelated layout opening")
        val returnScreen = (returned as NativePageLifecycle.ReturnDecision.Replace).screen
        lifecycle.removing(page, returnScreen) {}
        current = returnScreen
        lifecycle.installed(requireNotNull(current))
        assertEquals(2, retirements)
        assertTrue(lifecycle.blocksInput(parent), "the parent still needs its own fresh binding")
        var accepted = false
        lifecycle.qualify(parent, { true }, { accept, _ -> accepted = accept() }, { fail<Unit>("unexpected rejection") })
        assertTrue(accepted)
        assertFalse(lifecycle.blocksInput(parent))
    }
    @Test fun `callback failure after replacement never revives old host and clears the bracket for the successor`() {
        val original = Any()
        val page = Any()
        var current: Any? = original
        var retired = 0
        val lifecycle = NativePageLifecycle { current }
        lateinit var target: NativePageLifecycle.ReturnTarget<Any>
        target = NativePageLifecycle.ReturnTarget({ true }, { Any() }, { returned -> lifecycle.register(returned, target) { retired++ } })
        lifecycle.register(original, target) { retired++ }
        assertEquals(PageOpenResult.Failed, lifecycle.open(original, Runnable {
            lifecycle.removing(original, page) {}; current = page; lifecycle.installed(page); error("upstream failed after setScreen")
        }))
        assertEquals(1, retired)
        val returned = (lifecycle.prepareReturn(original) as NativePageLifecycle.ReturnDecision.Replace).screen
        current = returned; lifecycle.installed(returned)
        assertEquals(PageOpenResult.NotOpened, lifecycle.open(returned, Runnable {}))
        lifecycle.explicitlyClosed(returned)
        assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(returned))
    }
    @Test fun `returned host remains shielded until its own fresh qualification and changed menu cannot be accepted`() {
        val original = Any()
        val page = Any()
        var current: Any? = original
        val originalMenu = Any()
        var currentMenu = originalMenu
        var playerAlive = true
        var bindingRequests = 0
        val completions = mutableListOf<() -> Boolean>()
        val lifecycle = NativePageLifecycle { current }
        lateinit var target: NativePageLifecycle.ReturnTarget<Any>
        target = NativePageLifecycle.ReturnTarget({ currentMenu === originalMenu && playerAlive }, { Any() }, { returned ->
            lifecycle.register(returned, target) {}
            lifecycle.qualify(returned, { playerAlive }, { accept, _ ->
                bindingRequests++
                completions += accept
            }, {})
        })
        lifecycle.register(original, target) {}
        lifecycle.open(original, Runnable { lifecycle.removing(original, page) {}; current = page; lifecycle.installed(page) })
        val first = (lifecycle.prepareReturn(original) as NativePageLifecycle.ReturnDecision.Replace).screen
        current = first; lifecycle.installed(first)
        assertEquals(1, bindingRequests)
        assertTrue(lifecycle.blocksInput(first), "installed is not a server qualification")
        lifecycle.qualify(original, { true }, { _, _ -> fail<Unit>("retired Screen cannot request a binding") }, {})
        assertTrue(lifecycle.blocksInput(first), "a retired Screen cannot unblock its successor")
        assertTrue(completions.single().invoke(), "the new normal host binding must release its own input shield")
        assertFalse(lifecycle.blocksInput(first))
        lifecycle.removing(first, page) {}; current = page
        val second = (lifecycle.prepareReturn(first) as NativePageLifecycle.ReturnDecision.Replace).screen
        current = second; lifecycle.installed(second)
        assertEquals(2, bindingRequests)
        assertFalse(completions.first().invoke(), "late first-generation binding cannot unblock the next return")
        assertTrue(lifecycle.blocksInput(second))
        currentMenu = Any() // Reference replacement, even if a protocol container ID is reused.
        assertFalse(completions.last().invoke())
        assertFalse(lifecycle.mayAttach(second))
        assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(original))
        currentMenu = originalMenu
        lifecycle.invalidateAll()
        assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(first))
        playerAlive = false
        assertFalse(lifecycle.mayAttach(second))
    }
    @Test fun `same Screen repeated returns scope both success and failure to exact installed host attempt`() {
        for (replace in listOf(false, true)) {
            val parent = Any(); val page = Any()
            var current: Any? = parent
            var valid = true
            var failures = 0
            val successes = mutableListOf<() -> Boolean>()
            val rejections = mutableListOf<() -> Unit>()
            val lifecycle = NativePageLifecycle { current }
            lateinit var target: NativePageLifecycle.ReturnTarget<Any>
            fun request(screen: Any) = lifecycle.qualify(screen, { valid }, { accept, reject ->
                successes += accept; rejections += reject
            }, { failures++ })
            target = NativePageLifecycle.ReturnTarget({ valid }, { if (replace) Any() else it }, { screen ->
                lifecycle.register(screen, target) {}; request(screen)
            })
            lifecycle.register(parent, target) {}
            fun leave(screen: Any) { lifecycle.open(screen, Runnable { lifecycle.removing(screen, page) {}; current = page }) }
            leave(parent)
            val first = (lifecycle.prepareReturn(parent) as NativePageLifecycle.ReturnDecision.Replace).screen
            request(first); lifecycle.installed(first)
            assertEquals(0, successes.size, "Opening canceled or not yet actually installed")
            current = first; lifecycle.installed(first)
            repeat(3) { lifecycle.installed(first); request(first) }
            assertEquals(1, successes.size, "Init/resize cannot request twice")
            assertTrue(lifecycle.blocksInput(first))
            // Leave while the first binding is still waiting, then return to the same Screen.
            leave(first)
            val second = (lifecycle.prepareReturn(first) as NativePageLifecycle.ReturnDecision.Replace).screen
            current = second; lifecycle.installed(second)
            assertEquals(2, successes.size)
            assertFalse(successes[0](), "old success cannot unlock successor even with same Screen/group")
            rejections[0]()
            assertEquals(0, failures, "old failure must not close successor")
            assertTrue(lifecycle.blocksInput(second))
            assertTrue(successes[1]())
            rejections[1]()
            assertEquals(0, failures, "failure after settlement is inert")
            assertFalse(lifecycle.blocksInput(second))
            leave(second)
            val third = (lifecycle.prepareReturn(second) as NativePageLifecycle.ReturnDecision.Replace).screen
            current = third; lifecycle.installed(third)
            valid = false // Menu/player/connection facts are adapter supplied and reread on completion.
            assertFalse(successes[2]()); assertEquals(1, failures)
            assertFalse(lifecycle.mayAttach(third))
            rejections[2](); assertEquals(1, failures)
        }
    }

    @Test fun `closing or invalidation while binding is pending makes both callbacks inert`() {
        for (invalidate in listOf(false, true)) {
            val parent = Any(); var current: Any? = parent
            val lifecycle = NativePageLifecycle { current }
            var accepted: (() -> Boolean)? = null
            var rejected: (() -> Unit)? = null
            var failures = 0
            lateinit var target: NativePageLifecycle.ReturnTarget<Any>
            target = NativePageLifecycle.ReturnTarget({ true }, { it }, { screen ->
                lifecycle.register(screen, target) {}
                lifecycle.qualify(screen, { true }, { a, r -> accepted = a; rejected = r }, { failures++ })
            })
            lifecycle.register(parent, target) {}
            lifecycle.open(parent, Runnable { val page = Any(); lifecycle.removing(parent, page) {}; current = page })
            lifecycle.prepareReturn(parent); current = parent; lifecycle.installed(parent)
            if (invalidate) lifecycle.invalidateAll() else lifecycle.explicitlyClosed(parent)
            assertFalse(requireNotNull(accepted)()); requireNotNull(rejected)()
            assertEquals(0, failures)
            assertFalse(lifecycle.mayAttach(parent))
        }
    }
    @TestFactory fun `installed return creates a fresh host even for initialized parent and config reopening never resumes an old generation`() =
        listOf(false, true).map { replaceScreen -> DynamicTest.dynamicTest(if (replaceScreen) "backpack replaces retired Screen" else "shared initialized Screen keeps native identity") {
            val parent = Any()
            val page = Any()
            var current: Any? = parent
            var environmentValid = true
            var retired = 0
            var installed = 0
            val lifecycle = NativePageLifecycle { current }
            lateinit var target: NativePageLifecycle.ReturnTarget<Any>
            target = NativePageLifecycle.ReturnTarget({ environmentValid }, { if (replaceScreen) Any() else it }, { returned ->
                installed++
                lifecycle.register(returned, target) { retired++ }
            })
            lifecycle.register(parent, target) { retired++ }
            assertEquals(PageOpenResult.Opened, lifecycle.open(parent, Runnable {
                lifecycle.removing(parent, page) {}; current = page; lifecycle.installed(page)
            }))
            assertEquals(1, retired)
            val decision = lifecycle.prepareReturn(parent)
            assertTrue(decision is NativePageLifecycle.ReturnDecision.Replace, "return must use the installed-screen path, not depend on another Init.Post")
            val returned = (decision as NativePageLifecycle.ReturnDecision.Replace).screen
            assertEquals(!replaceScreen, returned === parent)
            lifecycle.installed(returned) // A canceled Opening must not attach a not-installed target.
            assertEquals(0, installed)
            current = returned
            lifecycle.installed(returned)
            lifecycle.installed(returned)
            assertEquals(1, installed)
            // Configuration may return to parent, then reopen the page outside openNativePage.
            lifecycle.removing(returned, page) {}; current = page; lifecycle.installed(page)
            assertEquals(2, retired)
            val next = lifecycle.prepareReturn(returned) as NativePageLifecycle.ReturnDecision.Replace
            current = next.screen
            lifecycle.installed(next.screen)
            assertEquals(2, installed)
            lifecycle.explicitlyClosed(next.screen)
            lifecycle.removing(next.screen, page) {}; current = page
            assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(parent),
                "closing the successor must also invalidate older parent references to a reused InventoryMenu")
            assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(next.screen))
            environmentValid = false
        } }
}
