package com.nullsora.latticeui.api.client

import com.nullsora.latticeui.client.host.UiMeasurementStage
import com.nullsora.latticeui.client.host.UiPerformanceMeasurement

/** Client-only scopes on the owning render thread. Optional integrations time actual calls, never invoke work to sample it.
 * A null scope means not recording / wrong owner / retired / wrong thread. Close in finally.
 * Nested scopes close in LIFO order and count actual calls (including same-stage reentry).
 * Off-thread close is inert; an expired scope never enters a successor recording.
 * All stages are inclusive. Unobserved stages are NOT evidence of zero work or probe support.
 */
object ClientUiDiagnostics {
    enum class Stage {
        JEI_EXTRA_AREAS,
        RESTORE_REPLY, RESTORE_GRANT,
    }
    private class Binding(val owner: Any, val measurement: UiPerformanceMeasurement, val valid: () -> Boolean) {
        val thread = Thread.currentThread()
    }
    private var binding: Binding? = null
    private val supported = java.util.EnumSet.noneOf(Stage::class.java)
    /** Initialization-thread safe. Call only after an adapter is registered.
     * Declaration is process-local capability, not evidence that a stage ran in a recording.
     */
    @JvmStatic @Synchronized fun support(stage: Stage) { supported.add(stage) }
    @Synchronized internal fun supportDescription(): String = supported.joinToString(",").ifEmpty { "none" }
    @Synchronized internal fun isSupported(stage: Stage): Boolean = supported.contains(stage)
    class Scope internal constructor(private val thread: Thread, private val finish: () -> Unit) : AutoCloseable {
        // A rejected off-thread close must not consume the legitimate render-thread close.
        override fun close() { if (Thread.currentThread() === thread) finish() }
    }
    internal fun attach(owner: Any, measurement: UiPerformanceMeasurement, valid: () -> Boolean) {
        if (measurement.isRecording) binding = Binding(owner, measurement, valid)
    }
    internal fun detach(measurement: UiPerformanceMeasurement) { if (binding?.measurement === measurement) binding = null }
    private fun current(owner: Any?): Binding? {
        val current = binding ?: return null
        if (Thread.currentThread() !== current.thread || owner != null && owner !== current.owner || !current.valid()) return null
        return current
    }
    internal fun event(owner: Any, event: com.nullsora.latticeui.client.host.UiDiagnosticEvent) {
        current(owner)?.measurement?.event(event)
    }
    @JvmStatic @JvmOverloads fun begin(stage: Stage, owner: Any? = null): Scope? {
        val current = current(owner) ?: return null
        val span = current.measurement.begin(UiMeasurementStage.valueOf(stage.name), coalesce = false) ?: return null
        return Scope(current.thread) {
            if (current.valid()) current.measurement.end(span) else current.measurement.discard(span)
        }
    }
}
