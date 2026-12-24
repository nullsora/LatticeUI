package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.diagnostics.UiMeasurementDimensions
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.client.extensions.geometry.HostGeometryDirectory
import com.nullsora.latticeui.shared.catalog.ModuleType
import com.nullsora.latticeui.client.interaction.*

import com.nullsora.latticeui.api.*
import com.nullsora.latticeui.api.client.*
import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.support.withNativeWidgetAudio
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.components.Button
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.TestFactory

class HostAreaPublicationTest {
    @TestFactory fun `moving the module property target and opening or closing its popup never republishes external areas`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                val second = requireNotNull(fixture.session.addModule(fixture.module.type))
                 val start = requireNotNull(second.displayBounds)
                 val title = fixture.beginDrag(second.instanceId)
                 val x = title.x + 100.0 - start.left
                 val y = title.y + 100.0 - start.top
                 assertTrue(fixture.panel.mouseDragged(x, y, 0))
                 assertTrue(fixture.panel.mouseReleased(x, y, 0))
                fixture.publish()
                val baseline = fixture.areas()
                val placements = mutableListOf<UiRect>()
                for (id in listOf(fixture.module.instanceId, second.instanceId)) {
                     fixture.panel.openTitleProperties(fixture.session, id, 1000, 700)
                    val bounds = requireNotNull(fixture.panel.inPlacePointerBounds)
                    placements += bounds
                    fixture.publish()
                    assertSame(baseline, fixture.areas())
                    assertEquals(UiSurface.IN_PLACE, UiSurfaceOrder.pointerOwner(bounds.left + 2, bounds.top + 2, fixture.panel.surfaceHits))
                    val dropdown = fixture.panel.inPlaceWidgets.filterIsInstance<com.nullsora.latticeui.client.editing.InPlaceDropdown.Field>().first()
                    assertTrue(withNativeWidgetAudio { fixture.panel.mouseClicked(dropdown.x + 1.0, dropdown.y + 1.0, 0) })
                    assertTrue(fixture.panel.mouseReleased(dropdown.x + 1.0, dropdown.y + 1.0, 0))
                    val popup = requireNotNull(fixture.panel.popupPointerBounds)
                    fixture.publish()
                    assertSame(baseline, fixture.areas())
                    assertEquals(UiSurface.POPUP, UiSurfaceOrder.pointerOwner(popup.left + 2, popup.top + 2, fixture.panel.surfaceHits))
                    assertTrue(fixture.panel.handleEscape()); fixture.publish()
                    assertSame(baseline, fixture.areas())
                    assertTrue(fixture.panel.handleEscape()); fixture.publish()
                    assertNull(fixture.panel.inPlacePointerBounds)
                    assertSame(baseline, fixture.areas())
                }
                assertNotEquals(placements[0], placements[1], "The actual panel moved, not just its target identifier")
            }
        } }

    @TestFactory fun `actual session drop and cancellation are distinct from a generic mouse release`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.performance.start(fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                fixture.performance.watchSession(fixture.session)
                 val start = fixture.beginDrag()
                 assertTrue(fixture.panel.mouseDragged(start.x + 180, start.y + 90, 0))
                 assertTrue(fixture.panel.mouseReleased(start.x + 180, start.y + 90, 1)) // Wrong button is not a drop.
                 assertTrue(fixture.panel.mouseReleased(start.x + 180, start.y + 90, 0))
                 val moved = fixture.beginDrag()
                 assertTrue(fixture.panel.mouseDragged(moved.x + 18, moved.y + 9, 0))
                 fixture.panel.cancelInput()
                 fixture.panel.cancelInput()
                fixture.performance.stop("test", fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                assertEquals(1, fixture.lines.count { "event=module_drop " in it })
                assertEquals(1, fixture.lines.count { "event=module_cancel " in it })
                assertTrue(fixture.lines.filter { "event=module_" in it }.all { "phase=MODULE_DRAG" in it })
            }
        } }
    @TestFactory fun `recording revisions describe actual published changes not polling or drag previews`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.performance.start(fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                fixture.publish()
                 val start = fixture.beginDrag()
                 assertTrue(fixture.panel.mouseDragged(start.x + 180, start.y + 90, 0))
                repeat(10) { fixture.publish() }
                 assertTrue(fixture.panel.mouseReleased(start.x + 180, start.y + 90, 0))
                fixture.publish()
                fixture.performance.stop("test", fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                val changes = fixture.lines.filter { "event=geometry_changed " in it }
                assertEquals(2, changes.size, "Only first publication and actual drop change exclusions")
                assertTrue(changes.last().contains("geometry=2..2"))
            }
        } }
    @TestFactory fun `a fixed taskbar reserves the whole bottom row even when all modules are minimized`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                assertTrue(fixture.session.minimizeModule(fixture.module.instanceId))
                val bounds = UiRect(0.0, 682.0, 1000.0, 18.0)
                fixture.publish(controls = bounds)
                val before = fixture.areas()
                assertEquals(listOf(HostGuiRect(0.0, 682.0, 1000.0, 18.0)), before)
                fixture.publish(controls = bounds)
                assertSame(before, fixture.areas())
                fixture.publish(controls = null)
                assertTrue(fixture.areas().isEmpty())
            }
        } }

    @TestFactory fun `viewport resize cancels an offscreen preview and refreshes clipped committed areas`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.publish()
                val before = fixture.areas()
                 fixture.beginDrag()
                 assertTrue(fixture.panel.mouseDragged(5000.0, 5000.0, 0))
                assertTrue(fixture.session.visibleModuleViews.single { it.instanceId == fixture.module.instanceId }.isOffscreen)
                fixture.publish()
                assertSame(before, fixture.areas(), "An invalid/offscreen preview cannot invalidate committed exclusions")
                fixture.resize(600, 400)
                assertFalse(fixture.session.hasInputCapture)
                fixture.publish()
                assertNotEquals(before, fixture.areas())
                val resized = fixture.bounds()
                assertTrue(covers(fixture.areas(), resized.left + 2, resized.top + 2))
                assertTrue(fixture.areas().all { it.x >= 0 && it.y >= 0 && it.x + it.width <= 600 && it.y + it.height <= 400 })
            }
        } }

    @TestFactory fun `overlapping footprints form a stable union with half pixel gaps even across layer changes`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                val module = fixture.module
                fun at(id: String, rect: UiRect) = module.copy(instanceId = id, displayBounds = rect, committedBounds = rect)
                val a = at("a", UiRect(10.5, 10.5, 72.0, 81.0))
                val b = at("b", UiRect(46.5, 46.5, 72.0, 81.0))
                val c = at("c", UiRect(119.0, 10.5, 72.0, 81.0))
                val covered = at("d", UiRect(11.0, 11.0, 18.0, 18.0))
                fun publish(modules: List<ModuleView>) =
                    fixture.publication.publish(200, 140, modules, listOf(UiRect(-5.0, 131.0, 20.0, 18.0)), null)
                publish(listOf(a, b, c, covered))
                val snapshot = fixture.areas()
                assertEquals(listOf(
                    HostGuiRect(10.5, 10.5, 72.0, 36.0),
                    HostGuiRect(119.0, 10.5, 72.0, 81.0),
                    HostGuiRect(10.5, 46.5, 108.0, 45.0),
                    HostGuiRect(46.5, 91.5, 72.0, 36.0),
                    HostGuiRect(0.0, 131.0, 15.0, 9.0),
                ), snapshot)
                assertFalse(covers(snapshot, 118.75, 60.0))
                publish(listOf(c, b, a.copy(alwaysOnTop = true)))
                assertSame(snapshot, fixture.areas(), "Order, pinning and fully covered interiors cannot move a sidebar")
            }
        } }

    @TestFactory fun `surface visibility and variant refresh independently of drag previews and native advice`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.publish()
                val bounds = fixture.bounds()
                val surface = mutableListOf(UiRect(850.0, 600.0, 40.0, 30.0))
                 val start = fixture.beginDrag()
                 assertTrue(fixture.panel.mouseDragged(start.x + 180, start.y + 90, 0))
                fixture.publish(surfaces = surface)
                assertTrue(covers(fixture.areas(), 855.0, 605.0), "A real panel change is not frozen with the module preview")
                assertTrue(covers(fixture.areas(), bounds.left + 2, bounds.top + 2))
                val oldSurface = fixture.areas()
                surface[0] = UiRect(850.0, 550.0, 40.0, 30.0)
                fixture.publish(surfaces = surface)
                assertTrue(covers(fixture.areas(), 855.0, 555.0))
                assertFalse(covers(fixture.areas(), 855.0, 605.0))
                assertTrue(covers(oldSurface, 855.0, 605.0), "Previously returned immutable snapshots cannot be mutated by later input lists")
                 fixture.panel.cancelInput()
                fixture.publish()
                assertFalse(covers(fixture.areas(), 855.0, 555.0), "Closing the panel removes its exclusion")

                 fixture.session.setMode(LayoutMode.EDIT)
                 assertTrue(fixture.session.setVariant(fixture.module.instanceId, "small"))
                fixture.publish()
                val small = fixture.bounds()
                assertFalse(covers(fixture.areas(), bounds.right - 2, bounds.bottom - 2))
                assertTrue(fixture.session.minimizeModule(fixture.module.instanceId))
                fixture.publish()
                assertFalse(covers(fixture.areas(), small.left + 2, small.top + 2))
                assertTrue(fixture.session.restoreModule(fixture.module.instanceId))
                fixture.publish()
                val restored = fixture.bounds()
                assertTrue(covers(fixture.areas(), restored.left + 2, restored.top + 2))
                val baseline = fixture.areas()
                fixture.session.setProtectedBounds(restored)
                fixture.publish()
                assertSame(baseline, fixture.areas())
                fixture.session.setProtectedBounds(null)
                fixture.publish()
                assertTrue(covers(fixture.areas(), restored.left + 2, restored.top + 2))
                val edited = fixture.areas()
                 fixture.session.setMode(LayoutMode.USE)
                fixture.publish()
                 assertSame(edited, fixture.areas(), "A mode/counter change without geometry must stay a cache hit")
                 fixture.session.setMode(LayoutMode.USE)

                fixture.publication.publish(1000, 700, fixture.session.visibleModuleViews, emptyList(), UiRect(0.0, 0.0, 20.0, 20.0), false)
                assertEquals(listOf(HostGuiRect(0.0, 0.0, 20.0, 20.0)), fixture.areas(), "A disabled overlay reserves only its surviving fallback control")
                fixture.publish()
                assertTrue(covers(fixture.areas(), restored.left + 2, restored.top + 2))
                fixture.live = false
                assertTrue(fixture.areas().isEmpty(), "Cache hits cannot bypass the directory's live-owner check")
                fixture.live = true
                fixture.current = Any()
                assertTrue(fixture.areas().isEmpty(), "Switching screen must not return the old cached areas")
            }
        } }

    @TestFactory fun `first publication during a captured drag uses saved geometry without requiring a warm cache`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                val bounds = fixture.bounds()
                 val start = fixture.beginDrag()
                 assertTrue(fixture.panel.mouseDragged(start.x + 180, start.y + 90, 0))
                val preview = fixture.bounds()
                fixture.publish()
                assertTrue(covers(fixture.areas(), bounds.left + 2, bounds.top + 2))
                assertFalse(covers(fixture.areas(), preview.right - 2, preview.bottom - 2))
                val beforeCancel = fixture.areas()
                 fixture.panel.cancelInput()
                fixture.publish()
                assertSame(beforeCancel, fixture.areas())
            }
        } }

    @TestFactory fun `retired publication does no more work and cannot revoke a successor with identical geometry`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.performance.start(fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                fixture.publish()
                val before = fixture.areas()
                fixture.publication.close()
                assertTrue(fixture.areas().isEmpty())
                fixture.publish(surfaces = listOf(UiRect(850.0, 600.0, 40.0, 30.0)))
                fixture.performance.stop("test", fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                assertTrue("calls=1 " in fixture.lines.single { "stage=geometry_publish " in it }, "Closed hosts must not keep updating a detached cache")

                val successor = Any()
                fixture.current = successor
                HostAreaPublication(fixture.directory.attach(successor) { true }, UiPerformanceMeasurement(kind)).use { next ->
                    next.publish(1000, 700, fixture.session.visibleModuleViews, emptyList(), null)
                    assertEquals(before, fixture.directory.snapshot(successor), "The next host needs its own initial publication even for identical geometry")
                    fixture.publication.close()
                    assertEquals(before, fixture.directory.snapshot(successor), "A late old close cannot revoke its successor")
                    assertTrue(fixture.areas().isEmpty(), "The old screen remains disqualified")
                }
                assertTrue(fixture.directory.snapshot(successor).isEmpty())
            }
        } }

    @TestFactory fun `rejected off thread publication cannot poison the next owner thread cache update`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.publish()
                val before = fixture.areas()
                val panel = listOf(UiRect(850.0, 600.0, 40.0, 30.0))
                val modules = fixture.session.visibleModuleViews
                java.util.concurrent.Executors.newSingleThreadExecutor().use { worker ->
                    worker.submit { fixture.publication.publish(1000, 700, modules, panel, null) }.get()
                }
                assertSame(before, fixture.areas(), "The public directory rejects work from a different thread")
                fixture.publication.publish(1000, 700, modules, panel, null)
                assertTrue(covers(fixture.areas(), 855.0, 605.0), "Rejected work must not make the real owner skip the same pending geometry")
            }
        } }

    @TestFactory fun `module dragging cannot move the taskbar or its management anchor`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                val bounds = UiRect(982.0, 682.0, 18.0, 18.0)
                fixture.panel.toggleOpen()
                fixture.panel.rebuild(1000, 700, controls = bounds) { it }
                val management = requireNotNull(fixture.panel.pointerBounds)
                fixture.publish(controls = bounds)
                val before = fixture.areas()
                val start = fixture.beginDrag()
                assertTrue(fixture.panel.mouseDragged(start.x + 180, start.y + 90, 0))
                fixture.panel.rebuild(1000, 700, controls = bounds) { it }
                assertEquals(management, fixture.panel.pointerBounds)
                fixture.publish(controls = bounds)
                assertSame(before, fixture.areas())
                assertTrue(fixture.panel.mouseReleased(start.x + 180, start.y + 90, 0))
                assertTrue(fixture.panel.isOpen, "Dragging the title cannot activate the gear")
                fixture.panel.rebuild(1000, 700, controls = bounds) { it }
                fixture.publish(controls = bounds)
                assertNotEquals(before, fixture.areas())
            }
        } }

    @TestFactory fun `static frames and canceled drag reuse one immutable projection without repeated work`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.performance.start(fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                fixture.publish()
                val before = fixture.areas()
                repeat(1000) {
                    fixture.publish()
                    assertSame(before, fixture.areas(), "An unchanged frame must not allocate and republish another public snapshot")
                }
                 val start = fixture.beginDrag()
                 repeat(10) { step ->
                     assertTrue(fixture.panel.mouseDragged(start.x + 18 * (step + 1), start.y + 90, 0))
                    fixture.publish()
                    assertSame(before, fixture.areas(), "Preview-only changes must remain cache hits")
                }
                 fixture.panel.cancelInput()
                fixture.publish()
                assertSame(before, fixture.areas(), "Cancel restores the same committed geometry rather than publishing the preview")
                fixture.performance.stop("test", fixture.dimensions, fixture.session.layoutMetrics, fixture.session.visibleModuleViews.size, fixture.session.mode)
                for (stage in listOf("geometry_project", "drawing_plan_build")) {
                    val line = fixture.lines.single { "stage=$stage " in it }
                    assertTrue("calls=1 " in line, "F8 must report one real $stage, not one per static or drag frame: $line")
                }
            }
        } }

    @TestFactory fun `module drag keeps the published committed surface until release in either host`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            Fixture(kind).use { fixture ->
                fixture.publish()
                val before = fixture.areas()
                val bounds = fixture.bounds()
                 val start = fixture.beginDrag()
                 repeat(10) { step ->
                     assertTrue(fixture.panel.mouseDragged(start.x + 18 * (step + 1), start.y + 90, 0))
                    fixture.publish()
                    assertEquals(before, fixture.areas(), "The public exclusion surface must not follow a moving preview")
                }
                val preview = fixture.bounds()
                assertNotEquals(bounds, preview, "The real drawing/input session must still move")
                 assertTrue(fixture.panel.mouseReleased(start.x + 180, start.y + 90, 0))
                fixture.publish()
                assertNotEquals(before, fixture.areas(), "Release must publish the final committed position")
                assertTrue(covers(fixture.areas(), preview.right - 2, preview.bottom - 2))
            }
        } }

    private class Fixture(kind: LayoutKind) : AutoCloseable {
        private val registry = ModuleRegistry.Builder(includeBuiltIns = false).apply {
            register(ModuleDefinition("test:area-cache", "test.areas", LayoutKind.entries.toSet(), InstancePolicy.MULTIPLE,
                listOf(DisplayVariant("default", "test.default", FootprintSpec.Fixed(ModuleGridSize(8, 8))),
                    DisplayVariant("small", "test.small", FootprintSpec.Fixed(ModuleGridSize(4, 4))))))
        }.freeze()
        val session = LayoutSession(kind, registry.types).also {
             it.resize(1000, 700)
        }
        val module = requireNotNull(session.addModule(registry.types.single()))
        val panel = ManagementPanel(session, {}, {}, inputFont = { null }).also { it.syncGeometry(1000, 700) }
        val screen = Any()
        var current: Any? = screen
        var live = true
        val directory = HostGeometryDirectory { current }
        private var width = 1000
        private var height = 700
        val dimensions get() = UiMeasurementDimensions(width, height, width, height, 1.0)
        val lines = mutableListOf<String>()
        private var time = 0L
        val performance = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { time++ }
        val publication = HostAreaPublication(directory.attach(screen) { live }, performance)

        fun publish(controls: UiRect? = null, surfaces: List<UiRect> = panel.externalOccupiedBounds) =
            publication.publish(width, height, session.visibleModuleViews, surfaces, controls)
         fun resize(width: Int, height: Int) {
             this.width = width; this.height = height
             session.resize(width, height)
             panel.syncGeometry(width, height)
         }
         fun beginDrag(id: String = module.instanceId) = session.titleInput(id, width, height, 0).also {
             assertTrue(panel.pressTitle(it.title, it.x, it.y, 0))
         }
        fun areas() = directory.snapshot(screen)
        fun bounds() = requireNotNull(session.visibleModuleViews.single { it.instanceId == module.instanceId }.displayBounds)
        override fun close() { publication.close(); panel.close(); session.close() }
    }

    companion object {
        private fun covers(areas: List<HostGuiRect>, x: Double, y: Double) =
            areas.any { x >= it.x && y >= it.y && x < it.x + it.width && y < it.y + it.height }
    }
}
