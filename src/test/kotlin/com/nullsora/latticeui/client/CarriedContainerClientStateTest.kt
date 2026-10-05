package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CarriedContainerClientStateTest {
    @Test
    fun `shared host accepts separate shulker banks and one ender but cannot grant a duplicate ender view`() {
        CarriedContainerClientState.reset()
        try {
            val a = CarriedContainerPackets.State(1000, 1001, 9, 0, CarriedKind.SHULKER, 0, 7)
            val b = CarriedContainerPackets.State(1002, 1003, 10, 0, CarriedKind.SHULKER, 35, 7)
            val ender = CarriedContainerPackets.State(1004, 1005, 11, 0, CarriedKind.ENDER, 2, 7)
            for (grant in listOf(a, b, ender)) {
                assertTrue(CarriedContainerClientState.mayActivateBatchGrant(grant))
                CarriedContainerClientState.opened(grant)
            }
            assertEquals(listOf(1001L, 1003L, 1005L), CarriedContainerClientState.readyTokens(7))
            assertFalse(CarriedContainerClientState.mayActivateBatchGrant(ender.copy(requestId = 1006, token = 1007,
                sourceInventoryIndex = 12, bankId = 3)))
            assertTrue(CarriedContainerClientState.mayActivateBatchGrant(ender.copy(requestId = 1006, token = 1007,
                sourceInventoryIndex = 12, bankId = 3, containerId = 8)))
            assertTrue(CarriedContainerClientState.beginClosing(ender.token))
            assertEquals(listOf(a.token, b.token), CarriedContainerClientState.readyTokens(7))
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `a retired public source permits only its same native callback to finish through surviving sibling tokens`() {
        CarriedContainerClientState.reset()
        try {
            val a = CarriedContainerPackets.State(1100, 1101, 9, 0, bankId = 0, containerId = 7)
            val b = CarriedContainerPackets.State(1102, 1103, 10, 0, bankId = 35, containerId = 7)
            CarriedContainerClientState.opened(a)
            CarriedContainerClientState.opened(b)
            val closed = mutableListOf<Long>()
            CarriedContainerClientState.withNativeInput(7, { closed += it }) {
                assertTrue(CarriedContainerClientState.sourceMovedWithinInput(7, a.token))
                assertEquals(listOf(b.token), CarriedContainerClientState.readyTokens(7))
                assertTrue(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
                assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 63, 63))
                assertFalse(CarriedContainerClientState.mayContinueNativeClick(8, 0, 63))
                assertFalse(CarriedContainerClientState.maySendVanillaClick)
            }
            assertEquals(listOf(a.token), closed)
            assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
            CarriedContainerClientState.closed(a.token)
            assertEquals(listOf(b.token), CarriedContainerClientState.readyTokens(7))
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `one native source pickup destination and optional return finish before Close without reauthorizing a bank`() {
        CarriedContainerClientState.reset()
        try {
            val state = CarriedContainerPackets.State(900, 901, 0, 0, bankId = 0, containerId = 7)
            CarriedContainerClientState.opened(state)
            val wire = mutableListOf<String>()
            CarriedContainerClientState.withNativeInput(7, { token -> wire += "Close $token"; wire += "cleanup" }) {
                assertEquals(listOf(901L), CarriedContainerClientState.readyTokens(7))
                wire += "token pickup 54"
                assertTrue(CarriedContainerClientState.sourceMovedWithinInput(7, 901))
                assertTrue(CarriedContainerClientState.readyTokens(7).isEmpty())
                assertFalse(CarriedContainerClientState.openRequested(902))
                assertFalse(CarriedContainerClientState.maySendVanillaClick) // other gestures remain blocked
                assertTrue(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
                wire += "native destination 0"
                assertTrue(CarriedContainerClientState.mayContinueNativeClick(7, 54, 63))
                wire += "native return 54"
                assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 63, 63))
                assertFalse(CarriedContainerClientState.mayContinueNativeClick(8, 0, 63))
                assertEquals(listOf("token pickup 54", "native destination 0", "native return 54"), wire)
            }
            assertEquals(listOf("token pickup 54", "native destination 0", "native return 54", "Close 901", "cleanup"), wire)
            assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(900)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(901)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `source keyboard cleanup belongs to its callback and cannot reset the next mouse gesture after Closed`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(910, 911, 0, 0, bankId = 0, containerId = 7))
            val events = mutableListOf<String>()
            CarriedContainerClientState.withNativeInput(7, { token -> events += "Close $token"; events += "keyboard cleanup" }) {
                events += "token Q"
                assertTrue(CarriedContainerClientState.sourceMovedWithinInput(7, 911))
                assertEquals(listOf("token Q"), events)
            }
            assertEquals(listOf("token Q", "Close 911", "keyboard cleanup"), events)
            assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
            assertFalse(CarriedContainerClientState.openRequested(912))
            CarriedContainerClientState.closed(911)
            CarriedContainerClientState.withNativeInput(7, { events += "unexpected delayed cleanup" }) {
                assertTrue(CarriedContainerClientState.maySendVanillaClick)
                events += "new mouse press"
            }
            CarriedContainerClientState.withNativeInput(7, { events += "unexpected delayed cleanup" }) {
                assertTrue(CarriedContainerClientState.maySendVanillaClick)
                events += "new mouse double click"
            }
            assertEquals(listOf("token Q", "Close 911", "keyboard cleanup", "new mouse press", "new mouse double click"), events)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `exceptional native source callback still closes and cleans up without lending continuation to nested or later callbacks`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(920, 921, 0, 0, bankId = 0, containerId = 7))
            val events = mutableListOf<String>()
            assertThrows(IllegalStateException::class.java) {
                CarriedContainerClientState.withNativeInput(7, { token -> events += "Close $token"; events += "cleanup" }) {
                    assertTrue(CarriedContainerClientState.sourceMovedWithinInput(7, 921))
                    CarriedContainerClientState.withNativeInput(7, { events += "unexpected nested close" }) {
                        assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
                    }
                    assertTrue(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
                    throw IllegalStateException("native callback failed")
                }
            }
            assertEquals(listOf("Close 921", "cleanup"), events)
            assertFalse(CarriedContainerClientState.mayContinueNativeClick(7, 0, 63))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.closed(921)
            CarriedContainerClientState.withNativeInput(7, { events += "unexpected late close" }) {
                assertTrue(CarriedContainerClientState.maySendVanillaClick)
            }
            assertEquals(listOf("Close 921", "cleanup"), events)
        } finally { CarriedContainerClientState.reset() }
    }
    @Test
    fun `chest and inventory banks keep separate receipts and stale host invalidation cannot revoke either`() {
        CarriedContainerClientState.reset()
        try {
            val inventory = CarriedContainerPackets.State(800, 801, 9, 0, bankId = 0)
            val chest = CarriedContainerPackets.State(802, 803, 10, 0, bankId = 0, containerId = 7)
            CarriedContainerClientState.opened(inventory)
            CarriedContainerClientState.opened(chest)
            assertEquals(listOf(803L), CarriedContainerClientState.readyTokens(7))
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5, containerId = 8)))
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5, bankId = 1)))
            assertEquals(listOf(inventory, chest), CarriedContainerClientState.accesses)
            assertTrue(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5)))
            val reused = chest.copy(requestId = 804, token = 805)
            CarriedContainerClientState.opened(reused)
            assertFalse(CarriedContainerClientState.invalidated(chest.copy(requestId = 0, status = 5)))
            assertEquals(listOf(inventory, reused), CarriedContainerClientState.accesses)
        } finally { CarriedContainerClientState.reset() }
    }
    @Test
    fun `all direct source states include bank thirty five and exact Close receipts cannot remove its reused token or siblings`() {
        CarriedContainerClientState.reset()
        try {
            val states = (0..35).map { bank ->
                CarriedContainerPackets.State(bank.toLong() + 500, bank.toLong() + 600, bank, 0,
                    if (bank == 35) CarriedKind.ENDER else CarriedKind.SHULKER, bank)
            }
            for (state in states) {
                assertTrue(CarriedContainerClientState.openRequested(state.requestId))
                CarriedContainerClientState.openResolved(state.requestId)
                CarriedContainerClientState.opened(state)
            }
            assertEquals(states, CarriedContainerClientState.accesses)
            assertEquals(states.map { it.token }, CarriedContainerClientState.readyTokens)
            assertThrows(IllegalStateException::class.java) {
                CarriedContainerClientState.opened(CarriedContainerPackets.State(536, 999, 35, 0, bankId = 36))
            }
            val oldLast = states.last()
            assertTrue(CarriedContainerClientState.beginClosing(oldLast.token))
            assertEquals(states.dropLast(1), CarriedContainerClientState.accesses)
            assertFalse(CarriedContainerClientState.openRequested(536))
            CarriedContainerClientState.invalidated(oldLast.token)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(states.first().token))
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertEquals(states.dropLast(1), CarriedContainerClientState.accesses)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(oldLast.token))
            val reused = oldLast.copy(requestId = 536, token = 636)
            assertTrue(CarriedContainerClientState.openRequested(reused.requestId))
            CarriedContainerClientState.openResolved(reused.requestId)
            CarriedContainerClientState.opened(reused)
            CarriedContainerClientState.invalidated(oldLast.token)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(oldLast.token))
            assertEquals(states.dropLast(1) + reused, CarriedContainerClientState.accesses)
            assertEquals(states.dropLast(1).map { it.token } + reused.token, CarriedContainerClientState.readyTokens)
            assertTrue(CarriedContainerClientState.beginClosing(states.first().token))
            assertTrue(CarriedContainerClientState.beginClosing(reused.token))
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(reused.token))
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(oldLast.token))
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertEquals(states.drop(1).dropLast(1), CarriedContainerClientState.accesses)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(states.first().token))
            assertFalse(CarriedContainerClientState.awaitingClose)
            assertFalse(CarriedContainerClientState.maySendVanillaClick) // all 34 siblings still authorize the menu
            assertEquals(states.drop(1).dropLast(1).map { it.token }, CarriedContainerClientState.readyTokens)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `parallel accesses keep siblings through exact multiple Close receipts and stale invalidation after bank reuse`() {
        CarriedContainerClientState.reset()
        try {
            val a = CarriedContainerPackets.State(201, 301, 9, 0, CarriedKind.SHULKER, 0)
            val b = CarriedContainerPackets.State(202, 302, 10, 0, CarriedKind.SHULKER, 1)
            val ender = CarriedContainerPackets.State(203, 303, 11, 0, CarriedKind.ENDER, 2)
            for (state in listOf(a, b, ender)) {
                assertTrue(CarriedContainerClientState.openRequested(state.requestId))
                assertFalse(CarriedContainerClientState.openRequested(state.requestId + 10))
                assertTrue(CarriedContainerClientState.awaitingOpen)
                CarriedContainerClientState.openResolved(state.requestId - 1)
                assertTrue(CarriedContainerClientState.awaitingOpen)
                CarriedContainerClientState.openResolved(state.requestId)
                CarriedContainerClientState.opened(state)
            }
            assertEquals(listOf(a, b, ender), CarriedContainerClientState.accesses)
            assertTrue(CarriedContainerClientState.beginClosing(a.token))
            assertEquals(listOf(b.token, ender.token), CarriedContainerClientState.readyTokens)
            assertTrue(CarriedContainerClientState.beginClosing(b.token))
            assertFalse(CarriedContainerClientState.beginClosing(a.token))
            assertFalse(CarriedContainerClientState.openRequested(204))
            assertEquals(listOf(ender), CarriedContainerClientState.accesses)
            CarriedContainerClientState.invalidated(a.token)
            CarriedContainerClientState.invalidated(b.token)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(999))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(b.token))
            assertTrue(CarriedContainerClientState.awaitingClose)
            assertEquals(listOf(ender.token), CarriedContainerClientState.readyTokens)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(a.token))
            assertFalse(CarriedContainerClientState.awaitingClose)
            assertFalse(CarriedContainerClientState.maySendVanillaClick) // ender still authorizes the whole menu

            val reused = CarriedContainerPackets.State(204, 304, 12, 0, CarriedKind.SHULKER, 0)
            assertTrue(CarriedContainerClientState.openRequested(reused.requestId))
            CarriedContainerClientState.openResolved(reused.requestId)
            CarriedContainerClientState.opened(reused)
            CarriedContainerClientState.invalidated(a.token) // delayed State for the old bank occupant
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(a.token))
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(b.token))
            assertEquals(listOf(ender, reused), CarriedContainerClientState.accesses)
            assertEquals(listOf(ender.token, reused.token), CarriedContainerClientState.readyTokens)
            assertTrue(CarriedContainerClientState.beginClosing(reused.token))
            assertTrue(CarriedContainerClientState.beginClosing(ender.token))
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(a.token))
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(ender.token))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(reused.token))
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
            assertFalse(CarriedContainerClientState.awaitingClose)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `server confirmed ender kind shares the same closing barrier then allows a new shulker access`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(50, 101, 9, 0, CarriedKind.ENDER, 0))
            assertEquals(CarriedKind.ENDER, CarriedContainerClientState.accesses.single().kind)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.beginClosing(101)
            assertFalse(CarriedContainerClientState.openRequested(51))
            CarriedContainerClientState.closed(100)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.closed(101)
            assertTrue(CarriedContainerClientState.openRequested(51))
            CarriedContainerClientState.openResolved(51)
            CarriedContainerClientState.opened(CarriedContainerPackets.State(51, 102, 10, 0, CarriedKind.SHULKER, 0))
            assertEquals(CarriedKind.SHULKER, CarriedContainerClientState.accesses.single().kind)
            assertEquals(listOf(102L), CarriedContainerClientState.readyTokens)
        } finally { CarriedContainerClientState.reset() }
    }
    @Test
    fun `closing removes authorization immediately but never permits vanilla clicks until matching server acknowledgement`() {
        CarriedContainerClientState.reset()
        try {
            CarriedContainerClientState.opened(CarriedContainerPackets.State(40, 91, 7, 0, bankId = 0))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            assertTrue(CarriedContainerClientState.beginClosing(91))
            assertTrue(CarriedContainerClientState.accesses.isEmpty())
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            assertFalse(CarriedContainerClientState.beginClosing(91)) // duplicate Close is not emitted
            CarriedContainerClientState.invalidated(91)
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
            CarriedContainerClientState.opened(CarriedContainerPackets.State(41, 92, 8, 0, bankId = 0))
            CarriedContainerClientState.invalidated(92)
            assertTrue(CarriedContainerClientState.accesses.isEmpty())
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `unanswered open keeps vanilla clicks blocked even across a screen replacement`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(123))
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.invalidated(91) // unrelated server invalidation cannot release an in-flight Open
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
