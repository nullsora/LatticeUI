package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.diagnostics.UiMeasurementDimensions
import com.nullsora.latticeui.client.diagnostics.UiMeasurementPhase
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.api.LayoutKind

import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.layout.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ClientUiDiagnosticsTest {
    private val dimensions = UiMeasurementDimensions(640, 338, 2560, 1351, 4.0)
    private val metrics = LayoutMetrics(0, 0, 0)

    @Test fun `integration scopes count real nested calls and report declared support independently of observation`() {
        val lines = mutableListOf<String>()
        var now = 0L
        var calls = 0
        val owner = Any()
        val measurement = UiPerformanceMeasurement(LayoutKind.SHARED_OVERLAY, lines::add, enabled = { true }) { now }
        ClientUiDiagnostics.support(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS)
        ClientUiDiagnostics.support(ClientUiDiagnostics.Stage.RESTORE_REPLY)
        measurement.start(dimensions, metrics, 7, LayoutMode.USE)
        ClientUiDiagnostics.attach(owner, measurement) { true }
        val outer = requireNotNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS, owner))
        try {
            calls++; now += 10
            val nested = ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS, owner)
            assertNotNull(nested, "Actual reentrant integration calls cannot be silently coalesced like host input forwarders")
            try { calls++; now += 10 } finally { nested?.close() }
            now += 10
        } finally { outer.close() }
        val failure = IllegalArgumentException("original")
        val caught = assertThrows(IllegalArgumentException::class.java) {
            val grant = ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_GRANT, owner)
            try { calls++; now += 20; throw failure } finally { grant?.close() }
        }
        assertSame(failure, caught)
        assertEquals(3, calls)
        measurement.stop("test", dimensions, metrics, 7, LayoutMode.USE)
        assertTrue(lines.single { "stage=jei_extra_areas " in it }.contains("calls=2 total=40ns"))
        assertTrue(lines.single { "stage=restore_grant " in it }.contains("calls=1 total=20ns"))
        assertTrue(lines.any { "probe=JEI_EXTRA_AREAS support=declared observed_calls=2" in it })
        assertTrue(lines.any { "probe=RESTORE_REPLY support=declared observed_calls=not_observed" in it })
        assertTrue(lines.any { "probe=RESTORE_GRANT support=not_declared observed_calls=1" in it })
        assertTrue(lines.any { "event=jei_extra_areas id=2 " in it && "parent=1" in it })
    }

    @Test fun `scope completion is thread confined and retired scopes cannot consume a successor stage`() {
        val lines = mutableListOf<String>()
        var reads = 0
        val owner = Any()
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { reads++.toLong() }
        measurement.start(dimensions, metrics, 7, LayoutMode.USE)
        ClientUiDiagnostics.attach(owner, measurement) { true }
        val old = requireNotNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS, owner))
        val before = reads
        java.util.concurrent.Executors.newSingleThreadExecutor().use { worker -> worker.submit { old.close() }.get() }
        assertEquals(before, reads, "Closing on the wrong thread is inert, including its clock")
        measurement.stop("old", dimensions, metrics, 7, LayoutMode.USE)
        lines.clear()
        measurement.start(dimensions, metrics, 7, LayoutMode.USE)
        ClientUiDiagnostics.attach(owner, measurement) { true }
        val next = requireNotNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS, owner))
        val activeReads = reads
        old.close()
        assertEquals(activeReads, reads, "An old Scope cannot end or time the successor's same stage")
        next.close(); next.close()
        measurement.stop("next", dimensions, metrics, 7, LayoutMode.USE)
        assertTrue(lines.single { "stage=jei_extra_areas " in it }.contains("calls=1 "))
    }

    @Test fun `same recording clock separates sent to reply waiting from inclusive reply and grant processing`() {
        val lines = mutableListOf<String>()
        var now = 0L
        val owner = Any()
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, lines::add, enabled = { true }) { now }
        measurement.start(dimensions, metrics, 7, LayoutMode.USE)
        ClientUiDiagnostics.attach(owner, measurement) { true }
        measurement.event(UiDiagnosticEvent.RESTORE_SENT)
        now = 100
        val reply = ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_REPLY, owner)
        ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_GRANT, owner).use { now += 20 }
        ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.RESTORE_GRANT, owner).use { now += 30 }
        reply?.close()
        measurement.event(UiDiagnosticEvent.RESTORE_COMPLETE)
        measurement.beginFrame(dimensions, 7, LayoutMode.USE, UiMeasurementPhase.USE)
        now += 5
        measurement.endFrame()
        measurement.stop("test", dimensions, metrics, 7, LayoutMode.USE)
        assertTrue(lines.any { "stage=restore_wait " in it && "total=100ns" in it && "kind=network_and_dispatch_wait" in it })
        assertTrue(lines.any { "stage=restore_reply " in it && "calls=1 total=50ns" in it })
        assertTrue(lines.any { "stage=restore_grant " in it && "calls=2 total=50ns" in it })
        assertTrue(lines.any { "timeline=frame frame=1 " in it && "afterEvent=5" in it })
        assertFalse(lines.any { "stage=jei_" in it }, "Two grant timings do not imply any actual JEI consumption or layout call")
        assertEquals(2, lines.count { "event=restore_grant " in it && "parent=2" in it })
    }

    @Test fun `public optional scopes are inert off recording and isolate thread owner and retired scopes`() {
        val owner = Any()
        var reads = 0
        var live = true
        val measurement = UiPerformanceMeasurement(LayoutKind.BACKPACK, {}, enabled = { true }) { reads++; reads.toLong() }
        assertNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS))
        ClientUiDiagnostics.attach(owner, measurement) { live }
        assertNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS))
        assertEquals(0, reads)
        measurement.start(dimensions, metrics, 7, LayoutMode.USE)
        ClientUiDiagnostics.attach(owner, measurement) { live }
        assertNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS, Any()))
        java.util.concurrent.Executors.newSingleThreadExecutor().use { worker ->
            assertNull(worker.submit<AutoCloseable?> { ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS) }.get())
        }
        assertEquals(1, reads)
        val old = ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS)
        assertNotNull(old)
        old?.close(); old?.close()
        live = false
        val stoppedReads = reads
        assertNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS))
        assertEquals(stoppedReads, reads)
        measurement.stop("test", dimensions, metrics, 7, LayoutMode.USE)
        old?.close()
        assertNull(ClientUiDiagnostics.begin(ClientUiDiagnostics.Stage.JEI_EXTRA_AREAS))
    }
}
