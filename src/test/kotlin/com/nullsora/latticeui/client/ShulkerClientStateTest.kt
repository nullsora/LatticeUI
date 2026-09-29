package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.ShulkerPackets
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShulkerClientStateTest {
    @Test
    fun `closing removes authorization immediately but never permits vanilla clicks until matching server acknowledgement`() {
        ShulkerClientState.reset()
        try {
            ShulkerClientState.opened(ShulkerPackets.State(40, 91, 7, 0))
            assertFalse(ShulkerClientState.maySendVanillaClick)
            assertTrue(ShulkerClientState.beginClosing(91))
            assertEquals(0, ShulkerClientState.token)
            assertEquals(-1, ShulkerClientState.source)
            assertFalse(ShulkerClientState.maySendVanillaClick)
            assertFalse(ShulkerClientState.beginClosing(91)) // duplicate Close is not emitted
            ShulkerClientState.invalidated()
            assertFalse(ShulkerClientState.maySendVanillaClick) // invalidation may precede Close ack
            ShulkerClientState.closed(90)
            assertFalse(ShulkerClientState.maySendVanillaClick)
            ShulkerClientState.closed(91)
            assertTrue(ShulkerClientState.maySendVanillaClick)
        } finally { ShulkerClientState.reset() }
    }

    @Test
    fun `server invalidation without a requested close can release input immediately`() {
        ShulkerClientState.reset()
        try {
            ShulkerClientState.opened(ShulkerPackets.State(41, 92, 8, 0))
            ShulkerClientState.invalidated()
            assertEquals(0L, ShulkerClientState.token)
            assertTrue(ShulkerClientState.maySendVanillaClick)
        } finally { ShulkerClientState.reset() }
    }

    @Test
    fun `unanswered open keeps vanilla clicks blocked even across a screen replacement`() {
        ShulkerClientState.reset()
        try {
            assertTrue(ShulkerClientState.openRequested(123))
            assertFalse(ShulkerClientState.maySendVanillaClick)
            ShulkerClientState.invalidated() // unrelated server invalidation cannot release an in-flight Open
            assertFalse(ShulkerClientState.maySendVanillaClick)
            ShulkerClientState.openResolved(122)
            assertFalse(ShulkerClientState.maySendVanillaClick)
            ShulkerClientState.openResolved(123)
            assertTrue(ShulkerClientState.maySendVanillaClick)
        } finally { ShulkerClientState.reset() }
    }

    @Test
    fun `incompatible client menu closes the successful server token without stranding pending open`() {
        ShulkerClientState.reset()
        try {
            assertTrue(ShulkerClientState.openRequested(124))
            // The State has arrived: even if local slot attachment fails, this Open is answered.
            ShulkerClientState.openResolved(124)
            assertTrue(ShulkerClientState.beginClosing(93))
            assertFalse(ShulkerClientState.maySendVanillaClick)
            ShulkerClientState.closed(93)
            assertTrue(ShulkerClientState.maySendVanillaClick)
        } finally { ShulkerClientState.reset() }
    }
}
