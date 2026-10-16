package com.nullsora.latticeui.client

import com.nullsora.latticeui.server.CarriedContainerPackets
import com.nullsora.latticeui.server.CarriedKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent
import net.minecraft.network.Connection
import net.minecraft.network.protocol.PacketFlow
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import org.junit.jupiter.api.Test

class CarriedContainerClientStateTest {
    @Test
    fun `lifecycle and invalid environment detach cancellation until a fresh same connection player resumes it`() {
        for (reason in listOf("lifecycle", "invalid-environment")) {
            val scope = com.nullsora.latticeui.layout.LayoutScope.multiplayer("lifecycle-cancel.example")
            val old = CarriedOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
            var current = old
            var sendingAllowed = true
            var sequence = 1000L
            val sent = mutableListOf<Long>()
            val cancellation = SharedRestoreCancellation({ ++sequence }, { sendingAllowed && it.sameEnvironment(current) }, { _, request -> sent += request.requestId; true })
            cancellation.cancel(scope, old)
            if (reason == "lifecycle") cancellation.resetEnvironment()
            else {
                sendingAllowed = false
                cancellation.releaseInactive()
                sendingAllowed = true
            }
            cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(1001, true), old.connection)
            assertTrue(cancellation.awaiting(scope, old.playerId), "a retired binding cannot become valid again without resume")
            current = CarriedOwnerIdentity(Any(), Any(), Any(), old.playerId, old.world, old.connection, 2)
            cancellation.resume(scope, current)
            assertEquals(listOf(1001L, 1002L), sent)
            cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(1001, true), current.connection)
            assertTrue(cancellation.awaiting(scope, current.playerId))
            cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(1002, true), current.connection)
            assertFalse(cancellation.awaiting(scope, current.playerId))
        }
    }

    @Test
    fun `disconnected public cancellation cannot accept its old receipt and resumes fresh without null or old logout detaching the new request`() {
        val scope = com.nullsora.latticeui.layout.LayoutScope.multiplayer("detach-cancel.example")
        val old = CarriedOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
        var current = old
        val sent = mutableListOf<Pair<Any?, Long>>()
        var sequence = 900L
        val cancellation = SharedRestoreCancellation({ ++sequence }, { it.sameEnvironment(current) }, { identity, request -> sent += identity.connection to request.requestId; true })
        cancellation.cancel(scope, old)
        cancellation.connectionClosed(old.connection)
        // Even before the environment supplier changes, logout retires this binding.
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(901, true), old.connection)
        assertTrue(cancellation.awaiting(scope, old.playerId))
        cancellation.resume(scope, old)
        assertEquals(listOf(old.connection to 901L, old.connection to 902L), sent)
        cancellation.connectionClosed(old.connection)
        current = CarriedOwnerIdentity(Any(), Any(), Any(), old.playerId, Any(), Any(), 2)
        cancellation.resume(scope, current)
        assertEquals(current.connection to 903L, sent.last())
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(902, true), old.connection)
        assertTrue(cancellation.awaiting(scope, current.playerId))
        cancellation.connectionClosed(null)
        cancellation.connectionClosed(old.connection)
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(903, true), current.connection)
        assertFalse(cancellation.awaiting(scope, current.playerId))
    }

    @Test
    fun `public cancellation follows a replacement connection but neither an old owner nor host resize can resend it`() {
        val scope = com.nullsora.latticeui.layout.LayoutScope.multiplayer("reconnect-cancel.example")
        val old = CarriedOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), Any(), 1)
        var current = old
        val sent = mutableListOf<Pair<Any?, Long>>()
        var sequence = 700L
        val cancellation = SharedRestoreCancellation({ ++sequence }, { it.sameEnvironment(current) }, { identity, request -> sent += identity.connection to request.requestId; true })
        cancellation.cancel(scope, old)
        current = CarriedOwnerIdentity(Any(), Any(), Any(), old.playerId, Any(), Any(), 2)
        cancellation.resume(scope, current)
        assertEquals(listOf(old.connection to 701L, current.connection to 702L), sent)
        cancellation.cancel(scope, old)
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(701, true), old.connection)
        assertEquals(2, sent.size)
        assertTrue(cancellation.awaiting(scope, current.playerId))
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(702, false), current.connection)
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(703, false), current.connection)
        repeat(5) { cancellation.resume(scope, current) }
        assertEquals(3, sent.size)
        current = CarriedOwnerIdentity(Any(), Any(), current.player, current.playerId, current.world, current.connection, 3)
        cancellation.resume(scope, current)
        assertEquals(current.connection to 704L, sent.last())
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(703, true), current.connection)
        assertTrue(cancellation.awaiting(scope, current.playerId))
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(704, true), current.connection)
        assertFalse(cancellation.awaiting(scope, current.playerId))
    }

    @Test
    fun `a rejected public cancellation retries fresh once and an old receipt cannot clear a later cancellation`() {
        val scope = com.nullsora.latticeui.layout.LayoutScope.multiplayer("retry-cancel.example")
        val connection = Any()
        val identity = CarriedOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), connection, 1)
        val sent = mutableListOf<CarriedContainerPackets.CancelSharedRestore>()
        var sequence = 600L
        val cancellation = SharedRestoreCancellation({ ++sequence }, { it.sameEnvironment(identity) }, { _, request -> sent += request; true })
        cancellation.cancel(scope, identity)
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(601, false), connection)
        assertEquals(listOf(601L, 602L), sent.map { it.requestId })
        repeat(4) { cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(601, false), connection) }
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(602, false), connection)
        assertEquals(2, sent.size, "rejection is not an unlimited resend loop")
        assertTrue(cancellation.awaiting(scope, identity.playerId))
        cancellation.cancel(scope, identity)
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(602, true), connection)
        assertTrue(cancellation.awaiting(scope, identity.playerId))
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(603, true), connection)
        assertFalse(cancellation.awaiting(scope, identity.playerId))
    }

    @Test
    fun `public cancellation sends immediately through a stock wait and only its exact accepted receipt permits a new open`() {
        val scope = com.nullsora.latticeui.layout.LayoutScope.multiplayer("cancel.example")
        val connection = Any()
        val identity = CarriedOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), connection, 1)
        val sent = mutableListOf<CarriedContainerPackets.CancelSharedRestore>()
        var sequence = 500L
        val cancellation = SharedRestoreCancellation({ ++sequence }, { it.sameEnvironment(identity) }, { _, request -> sent += request; true })
        val stock = CarriedInteractionSession<String>({ 0 }, {}, {})
        stock.bind(40)
        cancellation.cancel(scope, identity)
        assertEquals(listOf(CarriedContainerPackets.CancelSharedRestore(501)), sent)
        assertTrue(cancellation.awaiting(scope, identity.playerId))
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(500, true), connection)
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(501, true), Any())
        assertTrue(cancellation.awaiting(scope, identity.playerId))
        cancellation.accept(CarriedContainerPackets.SharedRestoreCancelled(501, true), connection)
        assertFalse(cancellation.awaiting(scope, identity.playerId))
        assertTrue(stock.waitingStock, "a preference acknowledgement is not an inventory receipt")
    }

    @Test
    fun `saved catalog and retired batch cannot answer an explicit open or release its layout input barrier`() {
        CarriedContainerClientState.reset()
        try {
            assertTrue(CarriedContainerClientState.openRequested(4000))
            CarriedContainerClientState.acceptSaved(CarriedContainerPackets.SavedState(4000, emptyList(), containerId = 7))
            assertTrue(CarriedContainerClientState.awaitingOpen)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.acceptBatch(CarriedContainerPackets.BatchState(4000, emptyList()))
            assertTrue(CarriedContainerClientState.awaitingOpen)
            assertFalse(CarriedContainerClientState.maySendVanillaClick)
            CarriedContainerClientState.openResolved(4000)
            assertTrue(CarriedContainerClientState.maySendVanillaClick)
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `production delayed real logout qualifies its connection by reference and cannot release an unrelated barrier`() {
        CarriedContainerClientState.reset()
        try {
            val old = Connection(PacketFlow.CLIENTBOUND)
            val current = Connection(PacketFlow.CLIENTBOUND)
            val identity = CarriedOwnerIdentity(Any(), Any(), Any(), java.util.UUID.randomUUID(), Any(), current, 1)
            assertFalse(identity.sameEnvironment(CarriedOwnerIdentity(identity.screen, identity.menu, identity.player,
                identity.playerId, identity.world, old, 1)))
            val grant = CarriedContainerPackets.State(3100, 3101, 9, 0, bankId = 0, containerId = 7, epoch = 41)
            CarriedContainerClientState.opened(grant)
            assertTrue(CarriedContainerClientState.beginClosing(grant.token))
            assertDoesNotThrow { LatticeUIClientEvents.loggedOut(ClientPlayerNetworkEvent.LoggingOut(null, null, old)) }
            assertTrue(CarriedContainerClientState.awaitingClose)
            // No actual Screen/player is attached in this worker. Separately pin the
            // production owner predicate to reference qualification, not a global reset.
            val node = ClassNode()
            javaClass.classLoader.getResourceAsStream("com/nullsora/latticeui/client/CarriedContainerClientState.class")!!.use {
                ClassReader(it).accept(node, 0)
            }
            val predicates = node.methods.filter { it.name.startsWith("connectionClosed") &&
                it.instructions.filterIsInstance<MethodInsnNode>().any { call -> call.name == "getConnection" } }
            assertTrue(predicates.isNotEmpty())
            assertTrue(predicates.all { method -> method.instructions.any { it.opcode == Opcodes.IF_ACMPNE || it.opcode == Opcodes.IF_ACMPEQ } })
            assertFalse(node.methods.single { it.name == "connectionClosed" }.instructions.filterIsInstance<MethodInsnNode>()
                .any { it.name == "reset" || it.name == "resetForLifecycle" })
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `production null logout notification neither throws nor releases an unrelated closing barrier`() {
        CarriedContainerClientState.reset()
        try {
            val grant = CarriedContainerPackets.State(3000, 3001, 9, 0, bankId = 0, containerId = 7, epoch = 40)
            CarriedContainerClientState.opened(grant)
            assertTrue(CarriedContainerClientState.beginClosing(grant.token))
            assertDoesNotThrow { LatticeUIClientEvents.loggedOut(ClientPlayerNetworkEvent.LoggingOut(null, null, null)) }
            assertTrue(CarriedContainerClientState.awaitingClose, "an unqualified logout cannot identify any grant owner")
        } finally { CarriedContainerClientState.reset() }
    }

    @Test
    fun `owner identity never adopts replacement screen menu player world connection or generation`() {
        val screen = Any(); val menu = Any(); val player = Any(); val world = Any(); val connection = Any()
        val playerId = java.util.UUID.randomUUID()
        val identity = CarriedOwnerIdentity(screen, menu, player, playerId, world, connection, 1)
        fun candidate(s: Any = screen, m: Any = menu, p: Any = player, w: Any = world, c: Any = connection, generation: Long = 1) =
            CarriedOwnerIdentity(s, m, p, playerId, w, c, generation)
        assertTrue(identity.sameHost(candidate()))
        assertFalse(identity.sameHost(candidate(s = Any())))
        assertFalse(identity.sameHost(candidate(m = Any())))
        assertFalse(identity.sameHost(candidate(generation = 2)))
        assertFalse(identity.sameEnvironment(candidate(p = Any()))) // Same UUID, different actual player.
        assertFalse(identity.sameEnvironment(candidate(w = Any())))
        assertFalse(identity.sameEnvironment(candidate(c = Any())))
        assertTrue(identity.sameEnvironment(candidate(s = Any(), m = Any(), generation = 2)))
    }

    @Test
    fun `Close acknowledgement and invalidation qualify the exact grant epoch not just container or token`() {
        CarriedContainerClientState.reset()
        try {
            val grant = CarriedContainerPackets.State(2000, 2001, 9, 0, bankId = 0, containerId = 7, epoch = 30)
            CarriedContainerClientState.opened(grant)
            assertFalse(CarriedContainerClientState.invalidated(grant.copy(requestId = 0, status = 5, epoch = 29)))
            assertEquals(listOf(grant), CarriedContainerClientState.accesses)
            assertTrue(CarriedContainerClientState.beginClosing(grant.token))
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(grant.token, 7, 29))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(grant.token, 8, 30))
            assertTrue(CarriedContainerClientState.awaitingClose)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(grant.token, 7, 30))
            assertFalse(CarriedContainerClientState.awaitingClose)
            val next = grant.copy(requestId = 2002, token = 2003, epoch = 31)
            CarriedContainerClientState.opened(next)
            CarriedContainerClientState.acceptClosed(CarriedContainerPackets.Closed(grant.token, 7, 30))
            assertFalse(CarriedContainerClientState.invalidated(grant.copy(requestId = 0, status = 5)))
            assertEquals(listOf(next), CarriedContainerClientState.accesses)
        } finally { CarriedContainerClientState.reset() }
    }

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
