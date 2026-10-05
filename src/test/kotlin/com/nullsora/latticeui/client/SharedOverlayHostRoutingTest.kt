package com.nullsora.latticeui.client

import com.nullsora.latticeui.layout.LayoutKind
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.server.CarriedContainerPackets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SharedOverlayHostRoutingTest {
    @Test
    fun `carried release withdraws before native hit resolution so outside body foreign slot remains the placement target`() {
        // Three-row chest and furnace: a foreign slot is NOT an appended carried bank.
        for (foreignIndex in listOf(63, 39)) {
            var shapeValid = true
            var overlayPresent = true
            var releaseTarget: Int? = null
            val calls = mutableListOf<String>()
            val routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false, false) },
                relinquish = { overlayPresent = false; calls += "withdraw" },
            )
            assertTrue(routing.attachedFrame())
            assertTrue(routing.nativeCallback(
                native = {
                    calls += "native release"
                    shapeValid = false
                    calls += "foreign append $foreignIndex"
                    val slot = routing.resolveTarget {
                        calls += "native findSlot"
                        // The native hit callback knows this outside-body slot. Before withdrawal
                        // the old overlay's empty bank display wrongly suppresses that callback.
                        if (overlayPresent) null else foreignIndex.also { calls += "native hit $it" }
                    }
                    // Native release's existing contract: a non-null Slot overrides outside-drop.
                    // Record its carried-item intent, without predicting any inventory mutation.
                    val nativeReleaseId = slot ?: -999
                    if (!routing.preInput { calls += "overlay slotClicked"; true }) {
                        releaseTarget = nativeReleaseId
                        calls += "native slotClicked $nativeReleaseId"
                    }
                    true
                },
                scoped = { native -> try { native() } finally { calls += "native finally" } },
            ))
            assertEquals(foreignIndex, releaseTarget, "carried item must target the foreign Slot, not outside-drop (-999)")
            assertEquals(listOf("native release", "foreign append $foreignIndex", "withdraw", "native findSlot",
                "native hit $foreignIndex", "native slotClicked $foreignIndex", "native finally"), calls)
            assertFalse(routing.grant { calls += "stale append and Ready"; true })
            assertFalse(routing.attachedFrame())
        }
    }

    @Test
    fun `shape change inside native callback keeps current original slot and ends revoked overlay frame`() {
        var shapeValid = true
        var live = true
        val calls = mutableListOf<String>()
        val routing = SharedOverlayHostRouting(
            observe = { SharedOverlayHostRouting.Context(live, shapeValid, false, false) },
            relinquish = { calls += "cleanup and save" },
        )
        assertTrue(routing.attachedFrame())
        assertTrue(routing.nativeCallback(
            native = {
                calls += "native press"
                shapeValid = false
                if (!routing.preInput { calls += "overlay slot"; true }) calls += "native slot"
                true
            },
            scoped = { native ->
                CarriedContainerClientState.withNativeInput(7, { calls += "Close $it" }) {
                    try { native() } finally { calls += "native callback finally" }
                }
            },
        ))
        assertFalse(routing.attachedFrame())
        assertFalse(routing.grant { calls += "stale Ready"; true })
        assertEquals(listOf("native press", "cleanup and save", "native slot", "native callback finally"), calls)
        live = false // The old reference cannot operate a different screen/menu after relinquishing.
        assertTrue(routing.nativeCallback({ calls += "other screen input"; false }, { it() }))
        assertEquals(4, calls.size)
    }

    @Test
    fun `confirmed inventory ownership never relinquishes malformed table even after the active mirror closes`() {
        var shapeValid = true
        var owned = true
        val calls = mutableListOf<String>()
        val routing = SharedOverlayHostRouting(
            observe = { SharedOverlayHostRouting.Context(true, shapeValid, owned, false) },
            relinquish = { calls += "relinquish" },
        )
        assertTrue(routing.attachedFrame()) // An actual accepted/attached inventory table, not Init.
        shapeValid = false
        for (input in listOf("press", "key", "slot", "drag", "scroll")) {
            assertNull(routing.resolveTarget { calls += "native owned target"; 63 })
            assertTrue(routing.preInput { calls += "overlay $input"; false })
            assertTrue(routing.nativeCallback({ calls += "native $input"; false }, { it() }))
        }
        assertFalse(routing.grant { calls += "append and Ready"; true })
        owned = false // Sticky confirmation remains for this same host, not a new capability guess.
        assertNull(routing.resolveTarget { calls += "native target after close"; 63 })
        assertTrue(routing.preInput { calls += "native after close"; false })
        assertTrue(routing.attachedFrame())
        assertTrue(calls.isEmpty())
        assertTrue(routing.preInput(allowBlocked = true) { calls += "cancel release capture"; true })
        assertTrue(routing.preInput(allowBlocked = true) { calls += "normal E close"; routing.close(); true })
        assertFalse(routing.attachedFrame())
        assertTrue(routing.nativeCallback({ calls += "stale native"; false }, { it() }))
        assertEquals(listOf("cancel release capture", "normal E close"), calls)
    }

    @Test
    fun `unowned pending shape change denies late grant and retains exact open close barriers before current native callback`() {
        CarriedContainerClientState.reset()
        try {
            var shapeValid = true
            val calls = mutableListOf<String>()
            val routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false,
                    CarriedContainerClientState.awaitingOpen || CarriedContainerClientState.awaitingClose) },
                relinquish = { calls += "cleanup and save" },
            )
            assertTrue(routing.attachedFrame())
            assertTrue(CarriedContainerClientState.openRequested(2001))
            shapeValid = false
            assertNull(routing.resolveTarget { calls += "native pending target"; 63 })
            assertTrue(routing.preInput { calls += "overlay press"; false })
            assertTrue(routing.nativeCallback({ calls += "native press"; false }, { it() }))
            assertTrue(routing.attachedFrame())
            val late = CarriedContainerPackets.State(2001, 2002, 9, 0, bankId = 0, containerId = 7)
            val accepted = routing.grant {
                calls += "append bank"
                CarriedContainerClientState.opened(late)
                calls += "Ready"
                true
            }
            assertFalse(accepted)
            // Same public receipt/barrier operations as acceptShared's denied-success path.
            CarriedContainerClientState.openResolved(late.requestId)
            assertTrue(CarriedContainerClientState.beginClosing(late.token))
            calls += "Close ${late.token}"
            assertTrue(CarriedContainerClientState.readyTokens.isEmpty())
            assertNull(routing.resolveTarget { calls += "native closing target"; 63 })
            assertTrue(routing.preInput { calls += "native while closing"; false })
            CarriedContainerClientState.closed(late.token - 1)
            assertNull(routing.resolveTarget { calls += "native target wrong Closed"; 63 })
            assertTrue(routing.preInput { calls += "native wrong Closed"; false })
            assertEquals(listOf("Close 2002"), calls)
            CarriedContainerClientState.closed(late.token)
            assertFalse(routing.preInput { calls += "stale overlay key"; true })
            routing.nativeCallback({ calls += "native key"; true }, { calls += "overlay scope"; it() })
            assertEquals(listOf("Close 2002", "cleanup and save", "native key"), calls)
            assertFalse(routing.grant { calls += "duplicate Ready"; true })
            assertFalse(routing.attachedFrame())
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `unowned shape change retires layout capture once and current press key and nested slot callback stay native`() {
        for (input in listOf("press", "key", "slot", "release", "drag", "scroll", "key release", "character")) {
            val session = LayoutSession(LayoutKind.SHARED_OVERLAY).also { it.resize(800, 600) }
            val panel = ManagementPanel(session, {}, {})
            panel.toggleOpen()
            panel.rebuild(800, 600, controls = UiRect(9.0, 9.0, 36.0, 63.0)) { it }
            session.setMode(LayoutMode.EDIT)
            val control = session.visibleModuleViews.single().displayBounds!!
            assertTrue(session.mouseClicked(control.left + 1, control.top + 1, 0))
            assertTrue(panel.capturePointerIfInside(100.0, 20.0, 0))
            var shapeValid = true
            val calls = mutableListOf<String>()
            lateinit var routing: SharedOverlayHostRouting
            routing = SharedOverlayHostRouting(
                observe = { SharedOverlayHostRouting.Context(true, shapeValid, false, false) },
                relinquish = {
                    panel.cancelInput()
                    session.close()
                    routing.close()
                    calls += "clear overlay widgets and own focus"
                    calls += "save layout"
                },
            )
            assertTrue(routing.attachedFrame()) // Init alone did not acquire inventory ownership.
            shapeValid = false // Another integration appends a real native-owned Slot.
            val consumed = routing.preInput { calls += "overlay $input"; true }
            if (!consumed) routing.nativeCallback(
                native = {
                    calls += "native $input"
                    // The original callback's private slotClicked adapter may still hold the old host.
                    if (!routing.preInput { calls += "overlay nested slot"; true }) calls += "native nested slot"
                    true
                },
                scoped = { calls += "overlay scope"; it() },
            )
            assertEquals(listOf("clear overlay widgets and own focus", "save layout", "native $input", "native nested slot"), calls)
            assertFalse(session.hasInputConsumption)
            assertFalse(panel.hasPointerCapture)
            assertFalse(session.hasInputCapture)
            assertFalse(routing.attachedFrame())
            assertFalse(routing.grant { calls += "append and Ready"; true })
            assertFalse(routing.preInput { calls += "stale overlay release"; true })
            assertEquals(4, calls.size)
        }
    }
}
