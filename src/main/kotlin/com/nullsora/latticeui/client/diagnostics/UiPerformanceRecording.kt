package com.nullsora.latticeui.client.diagnostics

import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.api.client.UiDiagnosticEvent
import com.nullsora.latticeui.api.LayoutKind
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component

/** The only game adapter for the common F8 ownership protocol. Opening precedes host init, not construction. */
object UiPerformanceRecording {
    @JvmStatic fun enabled(): Boolean = com.nullsora.latticeui.client.LatticeUIClientConfig.developmentEnabled
    private val controller = UiRecordingController<Screen>(enabled = ::enabled)
    private var currentHost: UiRecordingHost? = null
    private var armedWorld: Any? = null
    private var armedPlayer: Any? = null
    private var armedConnection: Any? = null
    private var recordingWorld: Any? = null
    private var recordingPlayer: Any? = null
    private var recordingConnection: Any? = null
    private fun notice(message: String) = Minecraft.getInstance().gui.setOverlayMessage(Component.literal("LatticeUI F8: $message"), false)
    internal fun prepare() {
        if (!enabled()) return
        val client = Minecraft.getInstance()
        if (client.screen == null && controller.arm(client.level != null &&
                client.player?.let { it.isAlive && !it.isRemoved } == true && client.connection?.connection?.isConnected == true)) {
            armedWorld = if (controller.armed) client.level else null
            armedPlayer = if (controller.armed) client.player else null
            armedConnection = if (controller.armed) client.connection?.connection else null
            notice(if (controller.armed) "armed for next supported screen (Opening onward)" else "preparation canceled")
        }
    }
    internal fun opening(screen: Screen?, candidate: UiRecordingHost?) {
        if (!enabled()) return
        if (controller.armed && !sameArmedEnvironment()) { reset(); notice("preparation canceled: environment changed") }
        if (controller.ownerScreen !== screen) finishOwner("screen_replaced")
        if (screen == null) { reset(); return }
        val wasArmed = controller.armed
        val kind = candidate?.kind
        controller.opening(screen, kind, candidate?.prepared)
        currentHost = candidate.takeIf { controller.ownerScreen === screen }
        if (wasArmed && controller.current(screen) != null) captureRecordingEnvironment()
        armedWorld = null; armedPlayer = null; armedConnection = null
        controller.current(screen)?.let { bind(screen, it) }
        if (wasArmed) notice(if (kind == null) "preparation canceled: unsupported screen" else "recording from LOWEST Opening hook; earlier work excluded")
    }
    private fun bind(screen: Screen, measurement: UiPerformanceMeasurement) {
        ClientUiDiagnostics.attach(screen, measurement) {
            controller.current(screen) === measurement && sameRecordingEnvironment() &&
                currentHost?.let { it.screen === screen && it.valid() } == true &&
                (Minecraft.getInstance().screen === screen || controller.isInitializing(screen))
        }
    }
    internal fun attach(screen: Screen, fallback: UiPerformanceMeasurement, host: UiRecordingHost?): UiPerformanceMeasurement {
        if (!enabled()) return fallback
        val measurement = controller.adopt(screen, fallback)
        if (measurement.isRecording) { currentHost = host; bind(screen, measurement); measurement.event(UiDiagnosticEvent.HOST_ATTACH) }
        return measurement
    }
    internal fun toggle(screen: Screen, measurement: UiPerformanceMeasurement, dimensions: UiMeasurementDimensions,
        metrics: com.nullsora.latticeui.layout.LayoutMetrics, visible: Int, mode: com.nullsora.latticeui.layout.LayoutMode,
        host: UiRecordingHost?): UiMeasurementToggle {
        if (!enabled()) return UiMeasurementToggle.DISABLED
        if (!controller.press()) return UiMeasurementToggle.HELD
        measurement.releaseToggle()
        val result = measurement.toggle(dimensions, metrics, visible, mode)
        if (measurement.isRecording) { controller.own(screen, measurement); currentHost = host; captureRecordingEnvironment(); bind(screen, measurement) }
        else { controller.clear("F8_stopped"); currentHost = null; clearRecordingEnvironment() }
        return result
    }
    @JvmStatic fun release() { controller.release() }
    @JvmStatic fun initPre(screen: Screen) { controller.initPre(screen) }
    internal fun initPost(screen: Screen, available: Boolean, pending: Boolean) {
        val wasRecording = controller.current(screen) != null
        controller.initPost(screen, available, pending)
        if (controller.ownerScreen == null) currentHost = null
        if (wasRecording && controller.current(screen) == null) notice("recording stopped: unsupported or incomplete initialization")
    }
    internal fun beginHostAttach(screen: Screen) = controller.current(screen)?.begin(UiMeasurementStage.HOST_ATTACH_WORK)
    internal fun endHostAttach(screen: Screen, span: UiMeasurementSpan?, attached: Boolean) {
        controller.current(screen)?.end(span)
        if (attached) controller.hostAttached(screen)
    }
    @JvmStatic fun closing(screen: Screen) {
        if (controller.ownerScreen === screen) { finishOwner("screen_closing"); controller.clear("screen_closing") }
        if (controller.ownerScreen == null) { currentHost = null; clearRecordingEnvironment() }
    }
    @JvmStatic fun tick() {
        if (!enabled()) return
        val client = Minecraft.getInstance()
        val owner = controller.ownerScreen
        val environmentCurrent = client.level != null && client.player != null && client.connection?.connection?.isConnected == true &&
            (!controller.armed || sameArmedEnvironment()) && (owner == null || sameRecordingEnvironment())
        val wasRecording = owner?.let { controller.current(it) != null } == true
        if (!environmentCurrent || owner != null && client.screen !== owner) finishOwner("environment_or_screen_lost")
        controller.poll(client.screen, environmentCurrent, currentHost?.pending?.invoke() == true)
        if (wasRecording && controller.ownerScreen == null && environmentCurrent && client.screen === owner)
            notice("recording stopped: initialization failed or retired")
        if (controller.ownerScreen == null) { currentHost = null; clearRecordingEnvironment() }
        if (!controller.armed) { armedWorld = null; armedPlayer = null; armedConnection = null }
    }
    private fun sameArmedEnvironment(): Boolean {
        val client = Minecraft.getInstance()
        return client.level === armedWorld && client.player === armedPlayer && client.connection?.connection === armedConnection
    }
    private fun captureRecordingEnvironment() {
        val client = Minecraft.getInstance()
        recordingWorld = client.level; recordingPlayer = client.player; recordingConnection = client.connection?.connection
    }
    private fun sameRecordingEnvironment(): Boolean {
        val client = Minecraft.getInstance()
        return recordingWorld != null && recordingPlayer != null && recordingConnection != null &&
            client.level === recordingWorld && client.player === recordingPlayer && client.connection?.connection === recordingConnection &&
            client.connection?.connection?.isConnected == true
    }
    private fun clearRecordingEnvironment() { recordingWorld = null; recordingPlayer = null; recordingConnection = null }
    private fun finishOwner(reason: String) {
        currentHost?.takeIf { it.screen === controller.ownerScreen }?.finish?.invoke(reason)
    }
    @JvmStatic fun reset() {
        finishOwner("environment_lost"); controller.reset(); currentHost = null; clearRecordingEnvironment()
        armedWorld = null; armedPlayer = null; armedConnection = null
    }
}

/** Host-supplied facts/capabilities. The recorder never searches concrete host implementations. */
internal class UiRecordingHost(val screen: Screen, val kind: LayoutKind,
    val prepared: UiPerformanceMeasurement?, val valid: () -> Boolean,
    val pending: () -> Boolean, val finish: (String) -> Unit)
