package com.nullsora.latticeui.client.diagnostics

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.layout.LayoutMetrics
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class UiPerformanceMeasurementTest {
    private val dimensions = UiMeasurementDimensions(640, 338, 2560, 1351, 4.0)
    private val metrics = LayoutMetrics(0, 0, 0)

    @Test fun `later JEI polling cannot erase restore and drop anchors or leave their retained durations unfinished`() {
        val lines = mutableListOf<String>()
        var now = 0L
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { now++ }
        measurement.start(dimensions, metrics, 7, LayoutMode.USE)
        measurement.event(UiDiagnosticEvent.OPENING)
        repeat(600) { measurement.measure(UiMeasurementStage.JEI_EXTRA_AREAS) {} }
        measurement.measure(UiMeasurementStage.RESTORE_REPLY) {
            repeat(1000) { measurement.measure(UiMeasurementStage.JEI_EXTRA_AREAS) {} }
            measurement.event(UiDiagnosticEvent.RESTORE_COMPLETE)
        }
        measurement.event(UiDiagnosticEvent.MODULE_DROP)
        measurement.geometryChanged()
        repeat(1000) { measurement.measure(UiMeasurementStage.JEI_EXTRA_AREAS) {} }
        measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)

        for (event in listOf("opening", "restore_reply", "restore_complete", "module_drop", "geometry_changed")) {
            assertEquals(1, lines.count { "timeline=event event=$event " in it }, "High-frequency later polls must not evict the trigger needed to interpret a retained frame: $event")
        }
        assertFalse("duration=unfinished" in lines.single { "timeline=event event=restore_reply " in it }, "A retained outer event must finish even after its general ring slot was overwritten")
        assertTrue(lines.count { "timeline=event" in it } <= 576, "Priority retention must still have a fixed memory/output bound")
    }

    @Test fun `post drop frames keep the drop milestone through geometry changes and expose waiting intervals`() {
        val lines = mutableListOf<String>()
        var now = 0L
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { now }
        measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
        measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.MODULE_DRAG)
        now = 10
        measurement.endFrame()
        now = 20
        measurement.event(UiDiagnosticEvent.MODULE_DROP)
        measurement.geometryChanged()
        // The spike can be BETWEEN frames, while the following envelope is cheap.
        now = 60_000_000
        measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.EDIT_IDLE)
        now += 10
        measurement.endFrame()
        measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)
        val frame = lines.single { "timeline=frame frame=2 " in it }
        assertTrue("duration=10ns" in frame)
        assertTrue("interval=60000000ns intervalPhase=MODULE_DRAG" in frame)
        assertTrue("afterEvent=2" in frame && "afterMilestone=1" in frame && "geometry=1..1" in frame)
        assertTrue(lines.single { "event=geometry_changed " in it }.contains("afterMilestone=1"))
    }

    @Test fun `bounded timeline retains opening plus recent drop and frame context after long polling`() {
        val lines = mutableListOf<String>()
        var now = 0L
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { now++ }
        measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
        measurement.event(UiDiagnosticEvent.OPENING)
        repeat(2000) { measurement.measure(UiMeasurementStage.JEI_EXTRA_AREAS) {} }
        measurement.event(UiDiagnosticEvent.MODULE_DROP)
        repeat(200) {
            measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.EDIT_IDLE)
            now += 20_000_000
            measurement.endFrame()
        }
        measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)
        assertEquals(512, lines.count { "timeline=event" in it })
        assertEquals(128, lines.count { "timeline=frame" in it })
        assertTrue(lines.any { "event=opening " in it })
        assertTrue(lines.any { "event=module_drop " in it })
        assertTrue(lines.any { "timeline=frame frame=200 " in it && "afterEvent=2002" in it })
        assertTrue(lines.any { "eventOverflow=1490 frameOverflow=72" in it })
    }

    @Test fun `drop timing keeps bounded ordered events and subsequent frames on the same clock`() {
        val lines = mutableListOf<String>()
        var now = 100L
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { now }
        measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
        measurement.setPhase(UiMeasurementPhase.MODULE_DRAG)
        measurement.measure(UiMeasurementStage.INPUT_RELEASE) { now += 50 }
        now += 100
        measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.EDIT_IDLE)
        now += 20_000_000
        measurement.endFrame()
        measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)
        assertTrue(lines.first().contains("schema=3"))
        assertTrue(lines.any { "event=input_release" in it && "at=0ns" in it && "duration=50ns" in it && "phase=MODULE_DRAG" in it })
        assertTrue(lines.any { "timeline=frame" in it && "frame=1" in it && "afterEvent=1" in it && "duration=20000000ns" in it })
    }

    @Test fun `an abandoned frame is reported unfinished and does not inflate the next envelope`() {
        val lines = mutableListOf<String>()
        var now = 0L
        var reads = 0
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { reads++; now }
        measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
        measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.EDIT_IDLE)
        now = 10
        measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.EDIT_IDLE)
        now = 30
        measurement.endFrame()
        measurement.stop("removed", dimensions, metrics, 7, LayoutMode.EDIT)
        assertTrue("frame starts=2 completed=1 unfinished=1" in lines.first())
        assertTrue("calls=1 total=20ns avg=20ns max=20ns" in lines.single { "stage=screen_pre_to_post" in it })
        val stopped = reads
        measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.MODULE_DRAG)
        measurement.endFrame()
        assertEquals(stopped, reads)
    }

    @Test fun `host recorders isolate their samples and geometry counters`() {
        val lines = mutableListOf<String>()
        var now = 0L
        val inventory = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { now }
        val overlay = UiPerformanceMeasurement(LayoutKind.SHARED_OVERLAY, lines::add, enabled = { true }) { now }
        inventory.start(dimensions, metrics, 7, LayoutMode.USE)
        overlay.start(dimensions, metrics, 3, LayoutMode.EDIT)
        inventory.measure(UiMeasurementStage.GEOMETRY_PUBLISH) { now += 100 }
        inventory.recordGeometry(20, 80)
        overlay.measure(UiMeasurementStage.WIDGET_REBUILD) { now += 300 }
        overlay.recordGeometry(5, 12)
        inventory.stop("F8", dimensions, metrics, 7, LayoutMode.USE)
        overlay.stop("F8", dimensions, metrics, 3, LayoutMode.EDIT)
        val backpack = lines.filter { "host=BACKPACK" in it }
        val shared = lines.filter { "host=SHARED_OVERLAY" in it }
        assertTrue("published rectangles=20..20, drawing quads=80..80" in backpack.first())
        assertTrue("published rectangles=5..5, drawing quads=12..12" in shared.first())
        assertFalse(backpack.any { "stage=widget_rebuild" in it })
        assertFalse(shared.any { "stage=geometry_publish" in it })
    }

    @TestFactory fun `recording observes real drawing plan misses without rebuilding static cached geometry`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val lines = mutableListOf<String>()
            var now = 0L
            val measurement = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { now++ }
            val cache = com.nullsora.latticeui.client.rendering.ModuleDrawingPlanCache { modules, appearances, protectedRegions ->
                measurement.measure(UiMeasurementStage.DRAWING_PLAN_BUILD) { com.nullsora.latticeui.client.rendering.ModuleDrawingPlan.create(modules, appearances, protectedRegions) }
            }
            val session = LayoutSession(kind).also { it.resize(640, 338) }
            try {
                measurement.start(dimensions, session.layoutMetrics, session.visibleModuleViews.size, session.mode)
                val plan = cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)
                repeat(1000) { assertSame(plan, cache.forLayout(session.layoutMetrics.calculationCount, session.visibleModuleViews)) }
                measurement.stop("F8", dimensions, session.layoutMetrics, session.visibleModuleViews.size, session.mode)
                val builds = lines.singleOrNull { "stage=drawing_plan_build" in it }
                assertNotNull(builds, "The same cache factory used by both hosts must time actual plan creation")
                assertTrue("calls=1 " in requireNotNull(builds), "Recording must not change drawing-plan cache policy")
            } finally { session.close() }
        } }

    @TestFactory fun `shared F8 toggle ignores repeats and old scopes cannot enter the next recording`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val lines = mutableListOf<String>()
            var now = 0L
            val measurement = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { now }
            assertEquals(UiMeasurementToggle.STARTED, measurement.toggle(dimensions, metrics, 7, LayoutMode.EDIT))
            val old = measurement.begin(UiMeasurementStage.INPUT_RELEASE)
            repeat(3) { assertEquals(UiMeasurementToggle.HELD, measurement.toggle(dimensions, metrics, 7, LayoutMode.EDIT)) }
            assertTrue(lines.isEmpty())
            measurement.releaseToggle()
            assertEquals(UiMeasurementToggle.STOPPED, measurement.toggle(dimensions, metrics, 7, LayoutMode.EDIT))
            measurement.releaseToggle()
            lines.clear()
            assertEquals(UiMeasurementToggle.STARTED, measurement.toggle(dimensions, metrics, 7, LayoutMode.USE))
            now = 1000
            measurement.end(old)
            assertThrows(IllegalArgumentException::class.java) {
                measurement.measure(UiMeasurementStage.INPUT_DRAG) { now += 50; throw IllegalArgumentException("same exception") }
            }
            measurement.measure(UiMeasurementStage.INPUT_DRAG) { now += 100 }
            measurement.releaseToggle()
            measurement.toggle(dimensions, metrics, 7, LayoutMode.USE)
            assertFalse(lines.any { "stage=input_release" in it }, "An unfinished old input must not be charged to a new sample")
            val drag = lines.single { "phase=USE stage=input_drag" in it }
            assertTrue("calls=2 total=150ns avg=75ns max=100ns" in drag, "Exceptions must release the timing scope without changing callback behavior")
        } }

    @TestFactory fun `rare slow drop callbacks remain visible beside their small percentile and average`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val lines = mutableListOf<String>()
            var now = 0L
            val measurement = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { now }
            measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
            measurement.setPhase(UiMeasurementPhase.MODULE_DRAG)
            repeat(19) { measurement.measure(UiMeasurementStage.INPUT_RELEASE) { now += 100_000 } }
            measurement.measure(UiMeasurementStage.INPUT_RELEASE) { now += 60_000_000 }
            measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)
            val release = lines.single { "phase=MODULE_DRAG stage=input_release" in it }
            assertTrue("calls=20 total=61900000ns avg=3095000ns max=60000000ns" in release)
            assertTrue("p95Upper<=100000ns" in release, "The percentile must not conceal the rare worst drop")
            assertTrue("over16.7ms=1 over50ms=1" in release)
        } }

    @TestFactory fun `frame envelope includes pre work and a released drag does not relabel the preceding frame gap`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val lines = mutableListOf<String>()
            var now = 0L
            val measurement = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { now }
            measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
            measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.MODULE_DRAG)
            measurement.measure(UiMeasurementStage.SCREEN_PRE) { now += 100 }
            now = 1000
            measurement.endFrame()
            now = 5000
            measurement.beginFrame(dimensions, 7, LayoutMode.EDIT, UiMeasurementPhase.EDIT_IDLE)
            now = 7000
            measurement.endFrame()
            measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)

            assertTrue(lines.first().contains("frame starts=2 completed=2 unfinished=0"), "Canceled/native-skipped frames must not disappear from the envelope sample")
            val drag = lines.single { "phase=MODULE_DRAG stage=screen_pre_to_post" in it }
            assertTrue("calls=1 total=1000ns avg=1000ns max=1000ns" in drag)
            val interval = lines.single { "phase=MODULE_DRAG stage=frame_start_interval" in it }
            assertTrue("calls=1 total=5000ns avg=5000ns max=5000ns" in interval)
            val idle = lines.single { "phase=EDIT_IDLE stage=screen_pre_to_post" in it }
            assertTrue("calls=1 total=2000ns avg=2000ns max=2000ns" in idle)
            assertTrue(lines.first().contains("not GPU time or FPS"))
        } }

    @TestFactory fun `stage timing includes nested work once and is entirely inactive outside a recording`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val lines = mutableListOf<String>()
            var now = 0L
            var clockReads = 0
            val measurement = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { clockReads++; now }
            assertEquals(42, measurement.measure(UiMeasurementStage.GEOMETRY_PUBLISH) { 42 })
            assertEquals(0, clockReads, "The non-recording path must not read a clock")
            assertTrue(lines.isEmpty(), "No per-frame logging")
            measurement.start(dimensions, metrics, 7, LayoutMode.EDIT)
            assertEquals(23, measurement.measure(UiMeasurementStage.GEOMETRY_PUBLISH) {
                now += 100
                measurement.measure(UiMeasurementStage.DRAWING_PLAN_BUILD) { now += 300 }
                now += 100
                measurement.measure(UiMeasurementStage.GEOMETRY_PUBLISH) { now += 200 }
                23
            })
            measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT)
            val publish = lines.singleOrNull { "phase=EDIT_IDLE stage=geometry_publish" in it }
            assertNotNull(publish, "Pre-render publication must have its own timing, outside host_render")
            assertTrue("calls=1 total=700ns avg=700ns max=700ns" in requireNotNull(publish))
            val plan = lines.single { "phase=EDIT_IDLE stage=drawing_plan_build" in it }
            assertTrue("calls=1 total=300ns avg=300ns max=300ns" in plan)
            val reads = clockReads
            measurement.measure(UiMeasurementStage.GEOMETRY_PUBLISH) { now += 1000 }
            assertEquals(reads, clockReads)
        } }

    @TestFactory fun `both hosts report use and editing separately instead of hiding them in a mixed average`() =
        LayoutKind.entries.map { kind -> DynamicTest.dynamicTest(kind.name) {
            val lines = mutableListOf<String>()
            var now = 0L
            val measurement = UiPerformanceMeasurement(kind, lines::add, enabled = { true }) { now }
            measurement.start(dimensions, metrics, 7, LayoutMode.USE)
            measurement.measure(UiMeasurementStage.HOST_RENDER) { now += 100 }
            measurement.setPhase(UiMeasurementPhase.EDIT_IDLE)
            measurement.measure(UiMeasurementStage.HOST_RENDER) { now += 300 }
            assertTrue(measurement.stop("F8", dimensions, metrics, 7, LayoutMode.EDIT))

            assertTrue(lines.all { "host=$kind" in it })
            val use = lines.singleOrNull { "phase=USE stage=host_render" in it }
            assertNotNull(use, "USE timing must remain independently visible in a mixed recording")
            assertTrue("calls=1 total=100ns avg=100ns max=100ns" in requireNotNull(use))
            val editing = lines.singleOrNull { "phase=EDIT_IDLE stage=host_render" in it }
            assertNotNull(editing)
            assertTrue("calls=1 total=300ns avg=300ns max=300ns" in requireNotNull(editing))
            assertFalse(measurement.isRecording)
            assertFalse(measurement.stop("again", dimensions, metrics, 7, LayoutMode.EDIT))
        } }
}
