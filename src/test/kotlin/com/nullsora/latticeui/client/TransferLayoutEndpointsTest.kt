package com.nullsora.latticeui.client

import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.session.scope.TransferLayoutEndpoints
import com.nullsora.latticeui.shared.layout.LayoutScope
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TransferLayoutEndpointsTest {
    private val endpoints = TransferLayoutEndpoints<Any>()
    private val a = Any()
    private val b = Any()

    @Test
    fun `equal but distinct connections do not share a pending or transferred endpoint`() {
        data class TestConnection(val value: Int)
        val previous = TestConnection(1)
        val transferred = TestConnection(1)
        assertEquals(previous, transferred)
        assertNotSame(previous, transferred)
        val endpoints = TransferLayoutEndpoints<TestConnection>()
        endpoints.loggedOut(previous)
        endpoints.connecting("b.example:25566")
        assertEquals("a.example:25565", endpoints.endpointFor(previous, "a.example:25565"))
        assertEquals("b.example:25566", endpoints.endpointFor(transferred, "a.example:25565"))
        endpoints.loggedIn(transferred)
        endpoints.loggedIn(transferred) // The same reference returning to play keeps its endpoint.
        assertEquals("b.example:25566", endpoints.endpointFor(transferred, "a.example:25565"))
        assertEquals("a.example:25565", endpoints.endpointFor(previous, "a.example:25565"))
        endpoints.loggedIn(previous) // Equal values still represent a genuinely different connection.
        assertEquals("a.example:25565", endpoints.endpointFor(previous, "a.example:25565"))
        assertEquals("a.example:25565", endpoints.endpointFor(transferred, "a.example:25565"))
    }

    @Test
    fun `transfer uses requested B endpoint rather than inherited A ServerData and preserves A`() {
        endpoints.connecting(null)
        endpoints.loggedIn(a)
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
        endpoints.loggedOut(a)
        endpoints.loggedOut(null) // ConnectScreen also calls disconnect after transfer teardown.
        endpoints.connecting("b.example:25566")
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
        assertEquals("b.example:25566", endpoints.endpointFor(b, "a.example:25565")) // before LoggingIn
        endpoints.loggedIn(b)
        assertEquals("b.example:25566", endpoints.endpointFor(b, "a.example:25565"))
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
        assertNotEquals(
            LayoutEnvironment.multiplayer(requireNotNull(endpoints.endpointFor(a, "a.example:25565"))),
            LayoutEnvironment.multiplayer(requireNotNull(endpoints.endpointFor(b, "a.example:25565"))),
        )
        assertNull(endpoints.endpointFor(null, "a.example:25565"))
        // Dimension changes do not create a new connection or endpoint.
        assertEquals("b.example:25566", endpoints.endpointFor(b, "a.example:25565"))
    }

    @Test
    fun `ordinary join and logout reset the transfer override`() {
        endpoints.connecting("b.example:25566")
        endpoints.loggedIn(b)
        endpoints.loggedOut(b)
        endpoints.connecting(null)
        endpoints.loggedIn(a)
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
    }

    @Test
    fun `failed or canceled transfer cannot contaminate next connection`() {
        endpoints.connecting("b.example:25566")
        assertNull(endpoints.endpointFor(null, "a.example:25565"))
        endpoints.connecting(null) // next ordinary join resets an unclaimed transfer
        endpoints.loggedIn(a)
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
        endpoints.connecting("b.example:25566")
        endpoints.loggedOut(null)
        endpoints.loggedIn(a)
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
    }

    @Test
    fun `transfer target survives a configuration prompt until LoggingIn`() {
        endpoints.loggedOut(a)
        endpoints.connecting("b.example:25566")
        // A resource-pack confirmation can replace ConnectScreen without ending the connection.
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
        assertNull(endpoints.endpointFor(null, "a.example:25565"))
        assertEquals("b.example:25566", endpoints.endpointFor(b, "a.example:25565"))
        endpoints.loggedIn(b)
        assertEquals("b.example:25566", endpoints.endpointFor(b, "a.example:25565"))
    }

    @Test
    fun `same connection returning from configuration retains transferred endpoint`() {
        endpoints.connecting("b.example:25566")
        endpoints.loggedIn(b)
        endpoints.loggedIn(b) // play -> configuration -> play, no ConnectScreen
        assertEquals("b.example:25566", endpoints.endpointFor(b, "a.example:25565"))
        endpoints.loggedIn(a) // genuinely new normal connection
        assertEquals("a.example:25565", endpoints.endpointFor(a, "a.example:25565"))
    }
}
