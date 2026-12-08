package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.client.extensions.geometry.HostGeometryDirectory
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.rendering.*
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.client.support.nativeTestFont
import com.nullsora.latticeui.client.session.scope.LayoutEnvironment
import com.nullsora.latticeui.client.storage.layout.LayoutStore
import com.nullsora.latticeui.client.storage.protection.ScreenProtectionStore
import com.nullsora.latticeui.protection.ScreenProtectionKey
import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit
import net.minecraft.client.gui.components.Button
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ClientHostGeometryTest {
    @TempDir lateinit var root: Path

    @Test fun `protection property and management surfaces keep external publication and their real pointer ordering`() {
        val scope = LayoutEnvironment.multiplayer("protection-areas.example")
        val body = UiRect(400.0, 300.0, 100.0, 100.0)
        val protection = ScreenProtectionStore(root.resolve("protection")).open(scope, ScreenProtectionKey("test.Screen", "test.Menu"))
            .also { it.updateGeometry(body, emptyMap()) }
        val layout = LayoutStore(root.resolve("layout")).open(scope, LayoutKind.SHARED_OVERLAY)
            .also { it.resize(1000, 700); it.setProtectedRegions(protection.effectiveRegions) }
        val panel = ManagementPanel(layout, {}, {}, protection = protection, inputFont = ::nativeTestFont)
        val screen = Any()
        val directory = HostGeometryDirectory { screen }
        HostAreaPublication(directory.attach(screen) { true }, UiPerformanceMeasurement()).use { publication ->
            fun publish() = publication.publish(1000, 700, panel.sharedDisplayModules(), panel.externalOccupiedBounds,
                panel.sharedControlsBounds(), protection.enabled, protection.effectiveRegions)
            try {
                panel.syncGeometry(1000, 700)
                panel.openProtection(); panel.toggleOpen()
                val target = requireNotNull(protection.regions.single().bounds)
                assertTrue(panel.mouseClicked(target.left + 4, target.top + 4, 0))
                assertTrue(panel.mouseReleased(target.left + 4, target.top + 4, 0))
                panel.rebuild(1000, 700) { it }
                val properties = requireNotNull(panel.inPlacePointerBounds)
                publish()
                assertTrue(directory.snapshot(screen).contains(HostGuiRect(properties.left, properties.top, properties.width, properties.height)))
                val hits = listOf(UiSurfaceHit(UiSurface.PROTECTION, target)) + panel.surfaceHits
                assertEquals(UiSurface.PROTECTION, UiSurfaceOrder.pointerOwner(target.left + 4, target.top + 4, hits))
                assertEquals(UiSurface.IN_PLACE, UiSurfaceOrder.pointerOwner(properties.left + 2, properties.top + 2, hits))
                assertTrue(panel.blocksInventoryInput(properties.left + 2, properties.top + 2))
                panel.toggleOpen(); panel.rebuild(1000, 700) { it }; publish()
                val management = requireNotNull(panel.pointerBounds)
                assertTrue(directory.snapshot(screen).contains(HostGuiRect(management.left, management.top, management.width, management.height)))
                assertEquals(UiSurface.MANAGEMENT, UiSurfaceOrder.pointerOwner(management.left + 2, management.top + 2, panel.surfaceHits))
                assertEquals(listOf(body), protection.effectiveRegions, "External panel filtering cannot mutate the protected native region")
            } finally { panel.close(); layout.close() }
        }
    }

    @TestFactory fun `existing host publishes exact committed drawing geometry and transient UI through a passive identity qualified accessor`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val definitions = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                register(ModuleDefinition("test:areas", "test.areas", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                    listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(8, 8))))))
            }.freeze()
            val session = LayoutSession(kind, definitions.types + listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER))
                 .also { it.resize(1000, 700) }
            val module = requireNotNull(session.addModule(definitions.types.single()))
            val panel = ManagementPanel(session, {}, {}, inputFont = { null })
            val screen = Any()
            var current: Any? = screen
            var live = true
            val directory = HostGeometryDirectory { current }
            val publisher = HostAreaPublication(directory.attach(screen) { live }, UiPerformanceMeasurement(kind))
            fun publish(enabled: Boolean = true, controls: UiRect? = null) {
                val modules = if (kind == LayoutKind.SHARED_OVERLAY) panel.sharedDisplayModules() else session.visibleModuleViews
                publisher.publish(1000, 700, modules, panel.externalOccupiedBounds, controls, enabled)
            }
            fun covers(areas: List<HostGuiRect>, x: Double, y: Double) = areas.any { x >= it.x && y >= it.y && x < it.x + it.width && y < it.y + it.height }
            try {
                publish()
                val bounds = requireNotNull(session.visibleModuleViews.single { it.instanceId == module.instanceId }.displayBounds)
                val areas = directory.snapshot(screen)
                assertTrue(covers(areas, bounds.left - 8, bounds.top + 1), "Published areas include the actual painted 9px module border, not only its footprint")
                assertFalse(covers(areas, bounds.left - 10, bounds.top + 1), "No arbitrary oversized outset may reserve unpainted gaps")
                val plan = ModuleDrawingPlan.create(session.visibleModuleViews)
                for (y in (bounds.top.toInt() - 10)..(bounds.bottom.toInt() + 10)) for (x in (bounds.left.toInt() - 10)..(bounds.right.toInt() + 10))
                    assertEquals(plan.containsSurface(x + .25, y + .25), covers(areas, x + .25, y + .25), "Projection must match the drawing plan's clipped edges/corners")
                val calculations = session.layoutMetrics.calculationCount
                repeat(5) { assertSame(areas, directory.snapshot(screen)) }
                assertEquals(calculations, session.layoutMetrics.calculationCount)
                assertThrows(UnsupportedOperationException::class.java) { (areas as MutableList<HostGuiRect>).clear() }
                java.util.concurrent.Executors.newSingleThreadExecutor().use { worker ->
                    assertTrue(worker.submit(java.util.concurrent.Callable { directory.snapshot(screen).isEmpty() }).get())
                }
                panel.toggleOpen(); panel.rebuild(1000, 700) { it }; publish()
                val management = requireNotNull(panel.pointerBounds)
                assertTrue(covers(directory.snapshot(screen), management.left + 2, management.top + 2))
                 panel.toggleOpen(); publish()
                 assertFalse(covers(directory.snapshot(screen), management.right - 2, management.top + 2))
                 val withoutPanel = directory.snapshot(screen)
                  panel.openTitleProperties(session, module.instanceId, 1000, 700)
                 val inPlace = requireNotNull(panel.inPlacePointerBounds)
                 publish()
                 assertSame(withoutPanel, directory.snapshot(screen), "Module properties are input surfaces, not external exclusions")
                 assertEquals(UiSurface.IN_PLACE, UiSurfaceOrder.pointerOwner(inPlace.left + 2, inPlace.top + 2, panel.surfaceHits))
                 assertTrue(panel.blocksPointer(inPlace.left + 2, inPlace.top + 2))
                val choice = panel.inPlaceWidgets.filterIsInstance<com.nullsora.latticeui.client.editing.InPlaceDropdown.Field>().first()
                assertTrue(withNativeWidgetAudio { panel.mouseClicked(choice.x + 1.0, choice.y + 1.0, 0) })
                assertTrue(panel.mouseReleased(choice.x + 1.0, choice.y + 1.0, 0))
                 val popup = requireNotNull(panel.popupPointerBounds)
                 publish()
                 assertSame(withoutPanel, directory.snapshot(screen), "A module-owned popup must not make the external layout jump")
                 assertEquals(UiSurface.POPUP, UiSurfaceOrder.pointerOwner(popup.left + 2, popup.top + 2, panel.surfaceHits))
                 assertTrue(panel.blocksInventoryInput(popup.left + 2, popup.top + 2))
                 assertTrue(panel.handleEscape()); publish()
                 assertSame(withoutPanel, directory.snapshot(screen))
                 assertTrue(panel.handleEscape())
                 assertEquals(LayoutMode.USE, session.mode)
                publish()
                val committed = directory.snapshot(screen)
                 val title = session.titleInput(module.instanceId, 1000, 700, 0)
                 assertTrue(panel.pressTitle(title.title, title.x, title.y, 0))
                 assertTrue(panel.mouseDragged(title.x + 108, title.y + 108, 0))
                publish()
                val preview = requireNotNull(session.visibleModuleViews.single { it.instanceId == module.instanceId }.displayBounds)
                assertNotEquals(bounds, preview, "The actual layout still exposes the moving preview to rendering")
                assertSame(committed, directory.snapshot(screen), "Public exclusions retain the committed geometry until drop or cancel")
                 panel.cancelInput()
                 assertEquals(LayoutMode.USE, session.mode)
                val carried = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(true))))
                publish()
                val carriedBounds = requireNotNull(carried.displayBounds)
                 assertTrue(covers(directory.snapshot(screen), carriedBounds.left + 2, carriedBounds.top + 2))
                 session.endCarriedContainer(carried.instanceId, false)
                 session.setMode(LayoutMode.EDIT) // Model fixture mutation, not a panel gesture.
                 assertTrue(session.hideModule(module.instanceId)); publish()
                assertFalse(covers(directory.snapshot(screen), bounds.left + 2, bounds.top + 2))
                val fallback = UiRect(0.0, 0.0, 20.0, 20.0)
                publish(false, fallback)
                assertEquals(listOf(HostGuiRect(0.0, 0.0, 20.0, 20.0)), directory.snapshot(screen), "Disabled overlay reserves only its real fallback control")
                live = false; assertTrue(directory.snapshot(screen).isEmpty()); live = true
                current = Any(); assertTrue(directory.snapshot(screen).isEmpty())
                val replacement = requireNotNull(current)
                val next = directory.attach(replacement) { true }
                next.publish(listOf(HostGuiRect(.25, .5, 18.0, 18.0)))
                publisher.close()
                assertEquals(listOf(HostGuiRect(.25, .5, 18.0, 18.0)), directory.snapshot(replacement), "Old host close cannot revoke its successor")
                next.close(); assertTrue(directory.snapshot(replacement).isEmpty())
            } finally { publisher.close(); panel.close(); session.close() }
        } }
}
