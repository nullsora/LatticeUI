package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.client.PageOpenResult
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Test

class NativePageLifecycleTest {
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
            lifecycle.closing(parent); current = page
            // An AbstractContainerScreen page is eligible for the ordinary shared host adapter.
            lifecycle.register(page, target) { retirements++ }
            lifecycle.installed(page)
        }))
        assertEquals(1, retirements)
        val returned = lifecycle.prepareReturn(parent)
        assertTrue(returned is NativePageLifecycle.ReturnDecision.Replace, "a nested native host is not an unrelated layout opening")
        lifecycle.closing(page)
        current = (returned as NativePageLifecycle.ReturnDecision.Replace).screen
        lifecycle.installed(requireNotNull(current))
        assertEquals(2, retirements)
        assertTrue(lifecycle.blocksInput(parent), "the parent still needs its own fresh binding")
        assertTrue(lifecycle.qualificationAccepted(parent))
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
            lifecycle.closing(original); current = page; lifecycle.installed(page); error("upstream failed after setScreen")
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
            bindingRequests++
            completions += { lifecycle.qualificationAccepted(returned) }
        })
        lifecycle.register(original, target) {}
        lifecycle.open(original, Runnable { lifecycle.closing(original); current = page; lifecycle.installed(page) })
        val first = (lifecycle.prepareReturn(original) as NativePageLifecycle.ReturnDecision.Replace).screen
        current = first; lifecycle.installed(first)
        assertEquals(1, bindingRequests)
        assertTrue(lifecycle.blocksInput(first), "installed is not a server qualification")
        assertFalse(lifecycle.qualificationAccepted(original), "a retired Screen cannot unblock its successor")
        assertTrue(completions.single().invoke(), "the new normal host binding must release its own input shield")
        assertFalse(lifecycle.blocksInput(first))
        lifecycle.closing(first); current = page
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
                lifecycle.closing(parent); current = page; lifecycle.installed(page)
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
            lifecycle.closing(returned); current = page; lifecycle.installed(page)
            assertEquals(2, retired)
            val next = lifecycle.prepareReturn(returned) as NativePageLifecycle.ReturnDecision.Replace
            current = next.screen
            lifecycle.installed(next.screen)
            assertEquals(2, installed)
            lifecycle.explicitlyClosed(next.screen)
            lifecycle.closing(next.screen); current = page
            assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(parent),
                "closing the successor must also invalidate older parent references to a reused InventoryMenu")
            assertEquals(NativePageLifecycle.ReturnDecision.Reject, lifecycle.prepareReturn(next.screen))
            environmentValid = false
        } }
}
