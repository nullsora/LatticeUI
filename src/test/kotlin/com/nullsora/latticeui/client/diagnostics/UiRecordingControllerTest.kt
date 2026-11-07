package com.nullsora.latticeui.client.diagnostics

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMetrics
import com.nullsora.latticeui.layout.LayoutMode
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class UiRecordingControllerTest {
    @Test fun `environment retirement cannot turn the same held native key into a fresh screen toggle`() {
        val controller = UiRecordingController<Any>(enabled = { true }) { UiPerformanceMeasurement(it, {}, enabled = { true }) { 0 } }
        val screen = Any()
        controller.arm(true)
        controller.opening(screen, LayoutKind.BACKPACK)
        controller.initPre(screen); controller.initPost(screen, true, false)
        controller.poll(screen, false, false)
        assertFalse(controller.press(), "Disconnect retires the recording, not the physical key's release obligation")
        controller.release()
        assertTrue(controller.press())
        assertFalse(controller.press())
        controller.release()
    }
    @Test fun `unqualified shared candidates are discarded but a deferred exact host can complete next tick`() {
        val lines = mutableListOf<String>()
        var reads = 0
        val controller = UiRecordingController<Any>(enabled = { true }) { UiPerformanceMeasurement(it, lines::add, enabled = { true }) { reads++.toLong() } }
        val screen = Any()
        val fallback = UiPerformanceMeasurement()
        controller.arm(true); controller.release(); controller.arm(true)
        controller.opening(screen, LayoutKind.BACKPACK)
        assertEquals(0, reads, "Canceled preparation must never start")
        controller.release(); controller.arm(true)
        controller.opening(screen, null)
        assertEquals(0, reads, "An unsupported Opening must never start")
        controller.release(); controller.arm(true)
        controller.opening(screen, LayoutKind.SHARED_OVERLAY)
        controller.initPre(screen)
        controller.initPost(screen, false, false)
        assertSame(fallback, controller.adopt(screen, fallback))
        assertTrue(lines.isEmpty(), "A shared candidate rejected by real Init qualification is not an unrelated GUI recording")
        controller.release(); controller.arm(true)
        controller.opening(screen, LayoutKind.SHARED_OVERLAY)
        controller.initPre(screen)
        controller.initPost(screen, false, true)
        controller.poll(screen, true, true)
        val recording = controller.adopt(screen, fallback)
        assertTrue(recording.isRecording)
        assertFalse(controller.press(), "The held arming key cannot flip the newly attached recording")
        controller.hostAttached(screen)
        controller.poll(screen, true, false)
        assertSame(recording, controller.current(screen))
        controller.poll(Any(), true, false)
        assertFalse(recording.isRecording, "Cross-host replacement retires the deferred recording")
        assertNull(controller.ownerScreen)
        controller.release(); controller.arm(true)
        controller.poll(null, false, false)
        controller.opening(screen, LayoutKind.BACKPACK)
        assertFalse(controller.armed)
        assertNull(controller.current(screen), "Disconnect cannot carry preparation into another environment")
    }
    @Test fun `failed init without Post stops even if the same screen remains installed`() {
        val lines = mutableListOf<String>()
        var now = 0L
        val controller = UiRecordingController<Any>(enabled = { true }) { UiPerformanceMeasurement(it, lines::add, enabled = { true }) { now++ } }
        val screen = Any()
        controller.arm(true)
        controller.opening(screen, LayoutKind.BACKPACK)
        controller.initPre(screen)
        val old = requireNotNull(controller.current(screen)).begin(UiMeasurementStage.INPUT_RELEASE)
        controller.poll(screen, true, false)
        assertNull(controller.current(screen), "No Init.Post is not a recording of a valid initialized screen")
        assertNull(controller.ownerScreen, "Failed init must release screen references")
        assertTrue(lines.first().contains("initialization_failed_or_replaced"))
        controller.release()
        controller.arm(true)
        controller.opening(screen, LayoutKind.BACKPACK)
        requireNotNull(controller.current(screen)).end(old)
        controller.initPre(screen)
        controller.initPost(screen, true, false)
        controller.poll(screen, true, false)
        assertNotNull(controller.current(screen))
        controller.reset()
    }
    @Test fun `armed next opening records initialization before host adoption and never leaks to another screen`() {
        val lines = mutableListOf<String>()
        var reads = 0
        var now = 0L
        val controller = UiRecordingController<Any>(enabled = { true }) { UiPerformanceMeasurement(it, lines::add, enabled = { true }) { reads++; now } }
        val first = Any()
        val unrelated = Any()
        val fallback = UiPerformanceMeasurement()
        assertFalse(controller.arm(false))
        assertEquals(0, reads)
        assertTrue(controller.arm(true))
        assertFalse(controller.arm(true), "held F8 must not cancel/restart")
        controller.opening(first, LayoutKind.BACKPACK)
        now = 50
        val recording = controller.adopt(first, fallback)
        assertTrue(recording.isRecording, "Opening must start, not late host attachment")
        assertSame(fallback, controller.adopt(unrelated, fallback))
        recording.stop("closed", UiMeasurementDimensions(1, 1, 1, 1, 1.0), LayoutMetrics(0, 0, 0), 0, LayoutMode.USE)
        assertTrue(lines.any { "event=opening" in it && "at=0ns" in it })
        controller.release()
        assertTrue(controller.arm(true))
        controller.opening(unrelated, null)
        assertFalse(controller.armed, "an unsupported GUI consumes/cancels preparation")
        assertSame(fallback, controller.adopt(unrelated, fallback))
    }
}
