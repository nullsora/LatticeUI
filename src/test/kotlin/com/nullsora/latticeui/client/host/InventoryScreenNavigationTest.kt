package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.session.InventoryScreenNavigation
import com.nullsora.latticeui.client.session.NativePageLifecycle
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.DynamicTest
import com.nullsora.latticeui.client.interaction.ScreenInputRetirement
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement

/** Real routing/lifecycle seam without constructing a window or faking an InventoryMenu. */
class InventoryScreenNavigationTest {
    @TestFactory fun `validity reentry cannot create over another page clobber it or falsely report target installed`() =
        listOf("after close", "after create", "after install").map { stage -> DynamicTest.dynamicTest(stage) {
            val host = Any(); val root = Any(); val other = Any(); val replacement = Any()
            var current: Any? = host
            var phase = "host"
            var redirected = false
            var creates = 0; var installs = 0
            val navigation = InventoryScreenNavigation { current }
            val opened = navigation.open(host, { true }, {
                if (phase == stage && !redirected) { redirected = true; current = other }
                true
            }, { current = null; phase = "after close" }, {
                creates++; phase = "after create"; root
            }, { installs++; current = it; phase = "after install" })
            assertFalse(opened)
            assertSame(other, current)
            assertEquals(if (stage == "after close") 0 else 1, creates)
            assertEquals(if (stage == "after install") 1 else 0, installs)
            assertSame(replacement, navigation.opening(root, true) { replacement })
        } }

    @Test fun `same root survives resize canceled openings and nested child pages but not normal close`() {
        val host = Any(); val root = Any(); val replacement = Any(); val firstChild = Any(); val nestedChild = Any()
        var current: Any? = host
        val navigation = InventoryScreenNavigation { current }
        fun install(screen: Any?, container: Boolean) { current = screen; navigation.installed(screen, container) }
        assertTrue(navigation.open(host, { true }, { true }, { install(null, false) }, { root }, {
            install(navigation.opening(it, true) { replacement }, true)
        }))
        repeat(3) { navigation.installed(root, true); assertSame(root, navigation.opening(root, true) { replacement }) }
        // Opening alone is not a commit: another mod can cancel this proposed replacement.
        assertSame(replacement, navigation.opening(Any(), true) { replacement })
        navigation.installed(root, true)
        install(firstChild, false)
        navigation.installed(null, false) // stale installation observation cannot clear the actual child/root.
        install(nestedChild, false)
        navigation.explicitlyClosed(nestedChild)
        install(firstChild, false)
        install(navigation.opening(root, true) { replacement }, true)
        assertSame(root, current)
        // Native root onClose is distinct from removal for a child, even if its close is canceled.
        navigation.explicitlyClosed(root)
        assertSame(replacement, navigation.opening(root, true) { replacement })
        install(null, false)
        assertSame(replacement, navigation.opening(Any(), true) { replacement })
    }

    @TestFactory fun `null install new container environment invalidation and logout permanently retire the root`() =
        listOf("null", "container", "environment tick", "environment opening", "environment exception", "logout").map { reason ->
            DynamicTest.dynamicTest(reason) {
                val host = Any(); val root = Any(); val replacement = Any(); val child = Any()
                var current: Any? = host
                var valid = true
                var broken = false
                val navigation = InventoryScreenNavigation { current }
                assertTrue(navigation.open(host, { true }, { if (broken) error("environment gone") else valid },
                    { current = null }, { root }, { current = it; navigation.installed(it, true) }))
                current = child
                navigation.installed(child, false)
                when (reason) {
                    "null" -> { current = null; navigation.installed(null, false) }
                    "container" -> { current = replacement; navigation.installed(replacement, true) }
                    "environment tick" -> { valid = false; navigation.tick(); valid = true }
                    "environment opening" -> {
                        valid = false
                        assertSame(replacement, navigation.opening(root, true) { replacement })
                        valid = true
                    }
                    "environment exception" -> { broken = true; navigation.tick(); broken = false }
                    "logout" -> navigation.invalidateAll()
                }
                assertSame(replacement, navigation.opening(root, true) { replacement })
                assertSame(replacement, navigation.opening(Any(), true) { replacement })
            }
        }

    @TestFactory fun `rejected canceled and failed departures do not queue actions or leave a root exception`() =
        listOf("wrong owner", "busy or cursor guard", "invalid actor", "guard changes screen", "close canceled", "close replaced",
            "close throws", "create throws", "create replaces screen", "install canceled", "install replaced", "install throws",
            "actor lost during close", "actor lost during create", "actor lost during install").map { scenario ->
            DynamicTest.dynamicTest(scenario) {
                val host = Any(); val root = Any(); val replacement = Any()
                var current: Any? = if (scenario == "wrong owner") replacement else host
                var valid = scenario != "invalid actor"
                var closed = 0; var created = 0; var installed = 0
                val navigation = InventoryScreenNavigation { current }
                val result = navigation.open(host, {
                    if (scenario == "guard changes screen") current = replacement
                    scenario != "busy or cursor guard"
                }, { valid }, {
                    closed++
                    when (scenario) {
                        "close canceled" -> Unit
                        "close replaced" -> current = replacement
                        "close throws" -> error("close failed")
                        else -> current = null
                    }
                    if (scenario == "actor lost during close") valid = false
                }, {
                    created++
                    if (scenario == "create throws") error("create failed")
                    if (scenario == "create replaces screen") current = replacement
                    if (scenario == "actor lost during create") valid = false
                    root
                }, {
                    installed++
                    if (scenario == "install throws") error("install failed")
                    current = when (scenario) {
                        "install canceled" -> current
                        "install replaced" -> replacement
                        else -> it
                    }
                    if (scenario == "actor lost during install") valid = false
                    navigation.installed(current, true)
                })
                assertFalse(result)
                if (scenario in setOf("wrong owner", "busy or cursor guard", "invalid actor", "guard changes screen")) assertEquals(0, closed)
                if (scenario in setOf("close canceled", "close replaced", "close throws")) assertEquals(0, created)
                if (!scenario.startsWith("install") && scenario != "actor lost during install") assertEquals(0, installed)
                valid = true
                assertSame(replacement, navigation.opening(root, true) { replacement })
                val counts = listOf(closed, created, installed)
                current = Any() // A later arbitrary page cannot trigger a previously rejected click.
                val later = current
                navigation.tick()
                assertSame(later, current)
                assertEquals(counts, listOf(closed, created, installed))
            }
        }

    @Test fun `departure retires held host input and cannot reopen or requalify the old native parent`() {
        val host = Any(); val root = Any(); val replacement = Any()
        var current: Any? = host
        val pages = NativePageLifecycle { current }
        val input = ScreenInputRetirement(pages::tracks)
        val navigation = InventoryScreenNavigation { current }
        var nestedCreates = 0
        pages.register(host, NativePageLifecycle.ReturnTarget({ true }, { error("old parent must never return") }, {})) {}
        ClientModuleInputRetirement.clear()
        try {
            input.installed(host)
            input.mousePressed(host, 0)
            input.keyPressed(host, 69, 0)
            assertTrue(navigation.open(host, { true }, { true }, {
                assertFalse(navigation.open(host, { true }, { true }, {}, { nestedCreates++; Any() }, {}))
                pages.explicitlyClosed(host)
                current = null
                input.installed(null)
            }, { root }, {
                current = navigation.opening(it, true) { replacement }
                navigation.installed(current, true)
                input.installed(current)
            }))
            assertTrue(ClientModuleInputRetirement.consumeMouseRelease(0))
            assertFalse(ClientModuleInputRetirement.consumeMouseRelease(0))
            assertTrue(ClientModuleInputRetirement.consumeKeyRelease(69, 0))
            assertFalse(ClientModuleInputRetirement.consumeKeyRelease(69, 0))
            assertEquals(0, nestedCreates)
            assertFalse(pages.mayAttach(host))
            assertEquals(NativePageLifecycle.ReturnDecision.Reject, pages.prepareReturn(host))
        } finally { input.clear(); ClientModuleInputRetirement.clear() }
    }

    @TestFactory fun `lifecycle invalidation inside departure cannot rearm an exception or install a later target`() =
        listOf("close", "create", "install").map { stage -> DynamicTest.dynamicTest(stage) {
            val host = Any(); val root = Any(); val replacement = Any()
            var current: Any? = host
            var installs = 0
            val navigation = InventoryScreenNavigation { current }
            val opened = navigation.open(host, { true }, { true }, {
                current = null
                if (stage == "close") navigation.invalidateAll()
            }, {
                if (stage == "create") navigation.invalidateAll()
                root
            }, {
                installs++
                current = it
                if (stage == "install") navigation.invalidateAll()
            })
            assertFalse(opened)
            assertEquals(if (stage == "install") 1 else 0, installs)
            assertSame(replacement, navigation.opening(root, true) { replacement })
        } }

    @Test fun `departure closes the old host then installs only the chosen root and permits its child return`() {
        val host = Any(); val root = Any(); val child = Any(); val replacement = Any()
        var current: Any? = host
        var oldHostReplacements = 0
        val pages = NativePageLifecycle { current }
        pages.register(host, NativePageLifecycle.ReturnTarget({ true }, { oldHostReplacements++; Any() }, {})) {}
        val navigation = InventoryScreenNavigation { current }
        val trace = mutableListOf<String>()
        val opened = navigation.open(host, { true }, { true }, {
            trace += "close"
            pages.explicitlyClosed(host)
            current = null
            pages.removed(host)
        }, { trace += "create"; root }, { candidate ->
            assertNull(current, "the host's real close boundary must have finished before Opening")
            trace += "install"
            current = navigation.opening(candidate, true) { replacement }
        })
        assertTrue(opened)
        assertSame(root, current)
        assertEquals(listOf("close", "create", "install"), trace)
        current = child
        assertSame(root, navigation.opening(root, true) { replacement })
        assertSame(replacement, navigation.opening(Any(), true) { replacement }, "a different inventory identity is never exempt")
        assertSame(child, navigation.opening(child, false) { replacement }, "ordinary non-inventory child pages are untouched")
        assertEquals(NativePageLifecycle.ReturnDecision.Reject, pages.prepareReturn(host))
        assertFalse(pages.mayAttach(host))
        assertEquals(0, oldHostReplacements, "this route must not revive a parent through the native-page ticket")
    }
}
