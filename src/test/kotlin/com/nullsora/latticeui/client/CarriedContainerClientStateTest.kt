package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CarriedContainerClientStateTest {
    @Test
    fun `server confirmed ender kind shares the same closing barrier then allows a new shulker access`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(50, 101, 9, 0, CarriedKind.ENDER))
            assertEquals(CarriedKind.ENDER, CarriedContainerClientState.kind)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.beginClosing(101)
            assertFalse(CarriedContainerClientState.openRequested(51))
            CarriedContainerClientState.closed(100)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(101)
            assertTrue(CarriedContainerClientState.openRequested(51))
            CarriedContainerClientState.openResolved(51)
            CarriedContainerClientState.opened(CarriedContainerPackets.State(51, 102, 10, 0, CarriedKind.SHULKER))
            assertEquals(CarriedKind.SHULKER, CarriedContainerClientState.kind)
            assertEquals(102L, CarriedContainerClientState.token)
        } finally { CarriedContainerClientState.reset() }
    }
    @Test
    fun `closing removes authorization immediately but never permits vanilla clicks until matching server acknowledgement`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(40, 91, 7, 0))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            assertTrue(CarriedContainerClientState.beginClosing(91))
            assertEquals(0, CarriedContainerClientState.token)
            assertEquals(-1, CarriedContainerClientState.sourceInventoryIndex)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            assertFalse(CarriedContainerClientState.beginClosing(91)) // duplicate Close is not emitted
            CarriedContainerClientState.invalidated()
            assertFalse(CarriedContainerClientState.maySendVanillaClick) // invalidation may precede Close ack
            CarriedContainerClientState.closed(90)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(91)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `server invalidation without a requested close can release input immediately`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(41, 92, 8, 0))
            CarriedContainerClientState.invalidated()
            assertEquals(0L, CarriedContainerClientState.token)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `unanswered open keeps vanilla clicks blocked even across a screen replacement`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(123))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.invalidated() // unrelated server invalidation cannot release an in-flight Open
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.openResolved(122)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.openResolved(123)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `incompatible client menu closes the successful server token without stranding pending open`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(124))
            // The State has arrived: even if local slot attachment fails, this Open is answered.
            CarriedContainerClientState.openResolved(124)
            assertTrue(CarriedContainerClientState.beginClosing(93))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(93)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }
}
