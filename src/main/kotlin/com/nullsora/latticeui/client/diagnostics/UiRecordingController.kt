package com.nullsora.latticeui.client.diagnostics

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.layout.LayoutMetrics
import com.nullsora.latticeui.layout.LayoutMode

/** Identity-based recorder ownership. No game state, payloads or clock reads while idle. */
internal class UiRecordingController<S : Any>(
    private val enabled: () -> Boolean = { false },
    private val factory: (LayoutKind) -> UiPerformanceMeasurement = { UiPerformanceMeasurement(it) },
) {
    var armed = false
        private set
    private var held = false
    private var owner: S? = null
    val ownerScreen: S? get() = owner
    private var recording: UiPerformanceMeasurement? = null
    private var initializing = false
    private var awaitingInitPost = false
    private var deferred = false
    private var qualified = false
    private var initSpan: UiMeasurementSpan? = null
    fun press(): Boolean { if (!enabled() || held) return false; held = true; return true }
    fun arm(validGame: Boolean): Boolean {
        if (!validGame || !press()) return false
        armed = !armed
        return true
    }
    fun release() { held = false }
    fun opening(screen: S, kind: LayoutKind?, prepared: UiPerformanceMeasurement? = null) {
        if (!enabled()) return
        if (owner !== screen) clear("screen_replaced")
        if (!armed) return
        armed = false
        if (kind == null) return
        owner = screen
        initializing = true
        qualified = kind == LayoutKind.BACKPACK
        recording = (prepared ?: factory(kind)).also {
            it.start(UNKNOWN, ZERO, 0, LayoutMode.USE, UiRecordingOrigin.OPENING_HOOK)
            it.event(UiDiagnosticEvent.OPENING)
        }
    }
    fun adopt(screen: S, fallback: UiPerformanceMeasurement): UiPerformanceMeasurement =
        recording?.takeIf { owner === screen && it.isRecording } ?: fallback
    fun current(screen: S): UiPerformanceMeasurement? = recording?.takeIf { owner === screen && it.isRecording }
    fun isInitializing(screen: S): Boolean = owner === screen && initializing
    fun initPre(screen: S) {
        val current = current(screen) ?: return
        if (awaitingInitPost) { clear("init_reentered_without_post"); return }
        initializing = true; awaitingInitPost = true
        initSpan = current.begin(UiMeasurementStage.HOST_INIT)
    }
    fun initPost(screen: S, hostAvailable: Boolean, deferred: Boolean) {
        val current = current(screen) ?: return
        current.end(initSpan); initSpan = null; awaitingInitPost = false
        this.deferred = deferred && !hostAvailable
        if (hostAvailable || this.deferred) qualified = true
        initializing = this.deferred
        if (!hostAvailable && !this.deferred) clear("unsupported_init")
    }
    fun hostAttached(screen: S) {
        if (owner === screen && deferred) { deferred = false; initializing = false }
    }
    fun poll(screen: S?, environmentCurrent: Boolean, pendingInitialization: Boolean) {
        if (!environmentCurrent) { reset(); return }
        if (owner == null) return
        if (recording?.isRecording != true) { clear("already_stopped"); return }
        if (screen !== owner || awaitingInitPost || initializing && (!deferred || !pendingInitialization))
            clear("initialization_failed_or_replaced")
    }
    fun own(screen: S, measurement: UiPerformanceMeasurement) {
        if (!enabled() || !measurement.isRecording) return
        if (recording !== measurement) clear("recorder_replaced")
        owner = screen; recording = measurement; initializing = false; qualified = true
    }
    fun clear(reason: String) {
        if (qualified) recording?.stop(reason, UNKNOWN, null, 0, LayoutMode.USE) else recording?.discard()
        owner = null; recording = null; initializing = false; awaitingInitPost = false; deferred = false; qualified = false; initSpan = null
    }
    fun reset() { clear("environment_lost"); armed = false } // Only a physical release unlocks F8.
    companion object {
        val UNKNOWN = UiMeasurementDimensions(0, 0, 0, 0, 0.0)
        val ZERO = LayoutMetrics(0, null, null)
    }
}
