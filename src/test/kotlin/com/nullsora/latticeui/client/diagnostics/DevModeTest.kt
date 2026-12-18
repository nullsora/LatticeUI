package com.nullsora.latticeui.client.diagnostics

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.client.rendering.ModuleDrawingPlanCache
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import com.nullsora.latticeui.client.ClientDevelopmentSnapshot
import com.nullsora.latticeui.client.LatticeUIClientConfig
import com.nullsora.latticeui.client.host.NativeUiDiagnostics
import com.nullsora.latticeui.client.support.readCompiledClass
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.FieldInsnNode
import org.lwjgl.glfw.GLFW

class DevModeTest {
    @Test fun `only an explicit initial boolean true enables diagnostics and later file loads cannot hot toggle it`() {
        assertFalse(LatticeUIClientConfig.developmentEnabled, "unloaded client config is disabled")
        assertEquals(false, LatticeUIClientConfig.DEVELOPMENT_ENABLED.default)
        for (raw in listOf(null, false, "true", "false", 1, emptyList<Any>(), emptyMap<String, Any>())) {
            val snapshot = ClientDevelopmentSnapshot()
            assertFalse(snapshot.enabled)
            snapshot.capture(raw)
            assertFalse(snapshot.enabled, "invalid/missing value $raw is not an opt-in")
            snapshot.capture(true)
            assertFalse(snapshot.enabled, "changing a loaded false requires restart")
        }
        val enabled = ClientDevelopmentSnapshot()
        enabled.capture(true)
        assertTrue(enabled.enabled)
        enabled.capture(false)
        assertTrue(enabled.enabled, "no runtime shutdown/half-retirement on a file reload")
    }

    @Test fun `layout clocks are absent until explicit recording and counters results and normal caching stay independent`() {
        var reads = 0
        val reports = mutableListOf<String>()
        val recorder = UiPerformanceMeasurement(writeLine = reports::add, enabled = { true }, clock = { reads++; reads.toLong() })
        val measured = LayoutSession(measurement = recorder.layoutMeasurement)
        val ordinary = LayoutSession()
        fun exercise(layout: LayoutSession) {
            layout.resize(800, 600); layout.setMode(LayoutMode.EDIT)
            val main = layout.moduleViews.first { it.type == com.nullsora.latticeui.shared.catalog.ModuleType.INVENTORY_MAIN }
            assertTrue(layout.minimizeModule(main.instanceId)); assertTrue(layout.restoreModule(main.instanceId))
        }
        exercise(measured); exercise(ordinary)
        assertEquals(0, reads, "enabled but not explicitly recording never runs an optional layout clock")
        assertEquals(ordinary.moduleViews, measured.moduleViews)
        assertEquals(ordinary.layoutMetrics, measured.layoutMetrics)
        assertNull(measured.layoutMetrics.totalNanos)
        val dimensions = UiMeasurementDimensions(800, 600, 800, 600, 1.0)
        recorder.start(dimensions, measured.layoutMetrics, measured.visibleModuleViews.size, measured.mode)
        measured.resize(900, 600); ordinary.resize(900, 600)
        val main = measured.moduleViews.first { it.type == com.nullsora.latticeui.shared.catalog.ModuleType.INVENTORY_MAIN }
        assertTrue(measured.minimizeModule(main.instanceId)); assertTrue(measured.restoreModule(main.instanceId))
        assertTrue(ordinary.minimizeModule(main.instanceId)); assertTrue(ordinary.restoreModule(main.instanceId))
        assertTrue(reads > 0)
        assertNotNull(measured.layoutMetrics.totalNanos)
        assertNotNull(measured.layoutMetrics.placementEvaluationNanos)
        assertEquals(ordinary.visibleModuleViews, measured.visibleModuleViews)
        assertEquals(ordinary.layoutMetrics.calculationCount, measured.layoutMetrics.calculationCount)
        assertEquals(ordinary.layoutMetrics.placementEvaluationCount, measured.layoutMetrics.placementEvaluationCount)
        assertTrue(recorder.stop("explicit", dimensions, measured.layoutMetrics, measured.visibleModuleViews.size, measured.mode))
        val stopped = reads
        val count = measured.layoutMetrics.calculationCount
        val collected = measured.layoutMetrics.totalNanos
        val placement = measured.layoutMetrics.placementEvaluationNanos
        measured.resize(1000, 600)
        assertEquals(stopped, reads, "stop returns layout to the unmeasured path")
        assertNull(measured.layoutMetrics.lastNanos)
        assertEquals(collected, measured.layoutMetrics.totalNanos, "unmeasured work does not reset already collected cumulative time")
        assertEquals(placement, measured.layoutMetrics.placementEvaluationNanos)
        assertTrue(measured.layoutMetrics.calculationCount > count)
        measured.close(); ordinary.close()
    }

    @Test fun `off native diagnostic entry does not touch Minecraft and real event adapters gate before diagnostic ownership`() {
        assertFalse(UiPerformanceRecording.enabled())
        NativeUiDiagnostics.rawKey(GLFW.GLFW_KEY_F8, GLFW.GLFW_PRESS)
        NativeUiDiagnostics.rawKey(GLFW.GLFW_KEY_F8, GLFW.GLFW_RELEASE)
        NativeUiDiagnostics.opening(null)
        UiPerformanceRecording.tick()
        assertNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS))
        val prefix = "com/nullsora/latticeui/"
        val events = readCompiledClass(prefix + "client/LatticeUIClientEvents")
        for (entry in listOf("sharedKey", "sharedKeyRelease")) {
            val calls = events.methods.single { it.name == entry }.instructions.filterIsInstance<MethodInsnNode>()
            val gate = calls.indexOfFirst { it.owner == prefix + "client/diagnostics/UiPerformanceRecording" && it.name == "enabled" }
            val diagnostic = calls.indexOfFirst { it.name.startsWith("performanceKey") }
            assertTrue(gate >= 0 && diagnostic > gate, "$entry gates before its diagnostic consumption path")
        }
        for (host in listOf("LatticeInventoryScreen", "SharedOverlayHost")) {
            val node = readCompiledClass(prefix + "client/host/$host")
            for (entry in listOf("performanceKey", "performanceKeyReleased")) {
                val first = node.methods.single { it.name == entry }.instructions.filterIsInstance<MethodInsnNode>().first()
                assertEquals(prefix + "client/diagnostics/UiPerformanceRecording", first.owner)
                assertEquals("enabled", first.name)
            }
            assertTrue(node.fields.any { it.desc == "L${prefix}client/rendering/ModuleDrawingPlanCache;" }, "normal cache owned by host/C7, not a recording")
        }
        val config = readCompiledClass(prefix + "client/LatticeUIClientConfig")
        assertEquals("(Lnet/neoforged/fml/event/config/ModConfigEvent\$Loading;)V", config.methods.single { it.name == "loaded" }.desc)
        val references = config.methods.flatMap { it.instructions.filterIsInstance<MethodInsnNode>().map { call -> call.owner } +
            it.instructions.filterIsInstance<FieldInsnNode>().map { field -> field.owner } }
        assertTrue(references.none { it.startsWith("net/minecraft/client/") }, "common-safe registration declares no native client types")
    }

    @Test fun `default recorder cannot start sample timeline scope or report and never reads the clock`() {
        var reads = 0
        val reports = mutableListOf<String>()
        val recorder = UiPerformanceMeasurement(writeLine = reports::add, clock = { reads++; reads.toLong() })
        val layout = LayoutSession().also { it.resize(800, 600) }
        val dimensions = UiMeasurementDimensions(800, 600, 800, 600, 1.0)
        val owner = Any()
        recorder.start(dimensions, layout.layoutMetrics, 1, LayoutMode.USE)
        ClientUiDiagnostics.attach(owner, recorder) { true }
        try {
            recorder.event(UiDiagnosticEvent.OPENING)
            recorder.beginFrame(dimensions, 1, LayoutMode.USE, UiMeasurementPhase.USE)
            recorder.watchSession(layout)
            recorder.measure(UiMeasurementStage.HOST_RENDER) {}
            recorder.endFrame()
            val scope = ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS, owner)
            scope?.close()
            assertAll(
                { assertFalse(recorder.isRecording) },
                { assertNull(scope, "optional integration receives no sampling scope") },
                { assertNull(layout.editDiagnostic, "disabled recording installs no session observer") },
                { assertFalse(recorder.stop("disabled", dimensions, layout.layoutMetrics, 1, LayoutMode.USE)) },
                { assertEquals(0, reads) },
                { assertTrue(reports.isEmpty()) },
            )
        } finally { recorder.discard(); ClientUiDiagnostics.detach(recorder); layout.close() }
    }

    @Test fun `default controller neither consumes F8 nor prepares a recorder or retains a screen owner`() {
        var allocations = 0
        val controller = UiRecordingController<Any>(factory = { allocations++; UiPerformanceMeasurement(it) })
        val screen = Any()
        val armed = controller.arm(true)
        controller.opening(screen, LayoutKind.BACKPACK)
        assertAll(
            { assertFalse(armed) },
            { assertFalse(controller.press(), "disabled F8 is not a diagnostic press") },
            { assertFalse(controller.armed) },
            { assertNull(controller.ownerScreen) },
            { assertEquals(0, allocations, "no actual recorder/timeline factory while disabled") },
        )
        controller.reset()
    }

    @Test fun `default layout retains revision and drawing cache without fabricating collected time`() {
        val layout = LayoutSession().also { it.resize(800, 600) }
        val before = layout.layoutMetrics.calculationCount
        val cache = ModuleDrawingPlanCache()
        val original = cache.forLayout(before, layout.visibleModuleViews)
        assertSame(original, cache.forLayout(before, layout.visibleModuleViews))
        layout.setMode(LayoutMode.EDIT)
        val main = layout.moduleViews.first { it.type == com.nullsora.latticeui.shared.catalog.ModuleType.INVENTORY_MAIN }
        assertTrue(layout.minimizeModule(main.instanceId))
        assertTrue(layout.restoreModule(main.instanceId))
        val metrics = layout.layoutMetrics
        assertTrue(metrics.calculationCount > before)
        assertTrue(metrics.placementEvaluationCount > 0)
        assertNotSame(original, cache.forLayout(metrics.calculationCount, layout.visibleModuleViews))
        assertAll(
            { assertNull(metrics.totalNanos, "uncollected is not a fake zero duration") },
            { assertNull(metrics.lastNanos) },
            { assertNull(metrics.placementEvaluationNanos) },
        )
        layout.close()
    }
}
