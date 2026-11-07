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
import net.minecraft.client.gui.components.Button
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

class ClientHostGeometryTest {
    @TestFactory fun `existing host publishes exact committed drawing geometry and transient UI through a passive identity qualified accessor`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val definitions = ModuleRegistry.Builder(includeBuiltIns = false).apply {
                register(ModuleDefinition("test:areas", "test.areas", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                    listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(8, 8))))))
            }.freeze()
            val session = LayoutSession(kind, definitions.types + listOf(ModuleType.INVENTORY_CONTROLS, ModuleType.CARRIED_SHULKER))
                .also { it.resize(1000, 700); it.setMode(LayoutMode.EDIT) }
            val module = requireNotNull(session.addModule(definitions.types.single()))
            val panel = ManagementPanel(session, {}, {}, inputFont = { null })
            val screen = Any()
            var current: Any? = screen
            var live = true
            val directory = HostGeometryDirectory { current }
            val publisher = HostAreaPublication(directory.attach(screen) { live }, UiPerformanceMeasurement(kind))
            fun publish(enabled: Boolean = true, controls: UiRect? = null) {
                val modules = if (kind == LayoutKind.SHARED_OVERLAY) panel.sharedDisplayModules() else session.visibleModuleViews
                publisher.publish(1000, 700, modules, panel.surfaceHits.map { it.bounds }, controls, enabled)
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
                assertTrue(panel.mouseClicked(bounds.left + 2, bounds.top + 2, 0))
                assertTrue(panel.mouseReleased(bounds.left + 2, bounds.top + 2, 0))
                panel.rebuild(1000, 700) { it }
                val choice = panel.inPlaceWidgets.filterIsInstance<Button>().first { it.message.string.endsWith(" ▾") }
                assertTrue(withNativeWidgetAudio { panel.mouseClicked(choice.x + 1.0, choice.y + 1.0, 0) })
                assertTrue(panel.mouseReleased(choice.x + 1.0, choice.y + 1.0, 0))
                val popup = requireNotNull(panel.popupPointerBounds)
                publish()
                assertTrue(directory.snapshot(screen).contains(HostGuiRect(popup.left, popup.top, popup.width, popup.height)))
                assertTrue(panel.handleEscape()); publish()
                assertFalse(directory.snapshot(screen).contains(HostGuiRect(popup.left, popup.top, popup.width, popup.height)))
                panel.close()
                session.setMode(LayoutMode.EDIT)
                publish()
                val committed = directory.snapshot(screen)
                assertTrue(session.mouseClicked(bounds.left + 2, bounds.top + 2, 0))
                assertTrue(session.mouseDragged(bounds.left + 110, bounds.top + 110, 0))
                publish()
                val preview = requireNotNull(session.visibleModuleViews.single { it.instanceId == module.instanceId }.displayBounds)
                assertNotEquals(bounds, preview, "The actual layout still exposes the moving preview to rendering")
                assertSame(committed, directory.snapshot(screen), "Public exclusions retain the committed geometry until drop or cancel")
                session.cancelInput()
                session.setMode(LayoutMode.USE)
                val carried = requireNotNull(session.activateCarriedContainer(requireNotNull(session.planCarriedContainerOpen(true))))
                publish()
                val carriedBounds = requireNotNull(carried.displayBounds)
                assertTrue(covers(directory.snapshot(screen), carriedBounds.left + 2, carriedBounds.top + 2))
                session.endCarriedContainer(carried.instanceId, false)
                session.setMode(LayoutMode.EDIT)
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
