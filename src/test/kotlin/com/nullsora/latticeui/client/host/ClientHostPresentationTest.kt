package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.ClientHostGeometry
import com.nullsora.latticeui.api.client.ClientHostPresentation
import com.nullsora.latticeui.api.client.HostGuiRect
import com.nullsora.latticeui.api.client.HostGeometryPublisher
import com.nullsora.latticeui.client.extensions.geometry.HostGeometryAccess
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.protection.ScreenProtectionStore
import com.nullsora.latticeui.protection.ScreenProtectionKey
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Public reader through the production attach seam; no native host, window or GPU is run. */
class ClientHostPresentationTest {
    @TempDir lateinit var root: Path
    private class TestScreen : Screen(Component.empty())

    @Test fun `backpack presents without geometry only while attached live and current`() {
        val host = TestScreen()
        val other = TestScreen()
        var current: Screen? = host
        var live = true
        assertNull(ClientHostPresentation.activeKind(host), "A Screen object alone is not an attached host")
        HostGeometryAccess.attach(host, { current }, LayoutKind.BACKPACK) { live }.use {
            assertTrue(ClientHostGeometry.occupiedAreas(host).isEmpty())
            assertEquals(LayoutKind.BACKPACK, ClientHostPresentation.activeKind(host))
            assertNull(ClientHostPresentation.activeKind(other), "The same Screen class is not the same host")
            current = other
            assertNull(ClientHostPresentation.activeKind(host), "A child page or temporary inventory cannot inherit its parent")
            current = host
            assertEquals(LayoutKind.BACKPACK, ClientHostPresentation.activeKind(host))
            live = false
            assertNull(ClientHostPresentation.activeKind(host), "Environment loss is immediate, before the close callback")
            live = true
        }
        assertNull(ClientHostPresentation.activeKind(host))
    }

    @Test fun `off owner thread reads return no presentation without observing the client environment`() {
        val screen = TestScreen()
        var observations = 0
        HostGeometryAccess.attach(screen, { observations++; screen }, LayoutKind.BACKPACK) { observations++; true }.use {
            assertEquals(LayoutKind.BACKPACK, ClientHostPresentation.activeKind(screen))
            val before = observations
            Executors.newSingleThreadExecutor().use { worker ->
                assertNull(worker.submit(Callable { ClientHostPresentation.activeKind(screen) }).get())
            }
            assertEquals(before, observations, "Off-thread callers cannot even evaluate current/live predicates")
            assertEquals(LayoutKind.BACKPACK, ClientHostPresentation.activeKind(screen))
        }
    }

    @Test fun `committed public layer enable changes are immediate and independent of fallback exclusion geometry`() {
        val screen = TestScreen()
        val protection = ScreenProtectionStore(root).open(LayoutEnvironment.multiplayer("presentation.example"),
            ScreenProtectionKey("test.Screen", "test.Menu"))
        HostGeometryAccess.attach(screen, { screen }, LayoutKind.SHARED_OVERLAY, { protection.enabled }) { true }.use { publisher ->
            assertEquals(LayoutKind.SHARED_OVERLAY, ClientHostPresentation.activeKind(screen), "Empty geometry is still an enabled host")
            publisher.publish(listOf(HostGuiRect(0.0, 0.0, 20.0, 20.0)))
            val fallback = ClientHostGeometry.occupiedAreas(screen)
            assertTrue(protection.setEnabled(false))
            assertNull(ClientHostPresentation.activeKind(screen), "The surviving settings button is not an enabled public layer")
            assertSame(fallback, ClientHostGeometry.occupiedAreas(screen), "Presentation reads cannot remove or republish exclusions")
            assertTrue(protection.setEnabled(true))
            assertEquals(LayoutKind.SHARED_OVERLAY, ClientHostPresentation.activeKind(screen), "No new frame/publication is required")
            assertSame(fallback, ClientHostGeometry.occupiedAreas(screen))
        }
    }

    @Test fun `retirement during a live read cannot return the old kind or let old close revoke a same Screen successor`() {
        val screen = TestScreen()
        var replace = false
        var successor: HostGeometryPublisher? = null
        HostGeometryAccess.attach(screen, { screen }, LayoutKind.BACKPACK) {
            if (replace) {
                replace = false
                successor = HostGeometryAccess.attach(screen, { screen }, LayoutKind.SHARED_OVERLAY) { true }
            }
            true
        }.use { old ->
            try {
                assertEquals(LayoutKind.BACKPACK, ClientHostPresentation.activeKind(screen))
                replace = true
                assertNull(ClientHostPresentation.activeKind(screen), "A read that lost its attachment cannot publish the retired kind")
                assertEquals(LayoutKind.SHARED_OVERLAY, ClientHostPresentation.activeKind(screen))
                val areas = listOf(HostGuiRect(4.0, 5.0, 20.0, 20.0))
                requireNotNull(successor).publish(areas)
                old.close()
                old.publish(emptyList())
                assertEquals(LayoutKind.SHARED_OVERLAY, ClientHostPresentation.activeKind(screen))
                assertEquals(areas, ClientHostGeometry.occupiedAreas(screen))
            } finally { successor?.close() }
        }
        assertNull(ClientHostPresentation.activeKind(screen))
    }

}
