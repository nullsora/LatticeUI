package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.api.client.ClientUiDiagnostics
import com.nullsora.latticeui.layout.LayoutKind
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.network.chat.Component
import net.minecraft.world.inventory.InventoryMenu
import org.lwjgl.glfw.GLFW

/** The only game adapter for the common F8 ownership protocol. Opening precedes host init, not construction. */
object UiPerformanceRecording {
    private val controller = UiRecordingController<Screen>()
    private var armedWorld: Any? = null
    private var armedPlayer: Any? = null
    private var armedConnection: Any? = null
    private var recordingWorld: Any? = null
    private var recordingPlayer: Any? = null
    private var recordingConnection: Any? = null
    private fun notice(message: String) = Minecraft.getInstance().gui.setOverlayMessage(Component.literal("LatticeUI F8: $message"), false)
    @JvmStatic fun rawKey(key: Int, action: Int) {
        if (key != GLFW.GLFW_KEY_F8) return
        if (action == GLFW.GLFW_RELEASE) { controller.release(); return }
        val client = Minecraft.getInstance()
        if (action == GLFW.GLFW_PRESS && client.screen == null && controller.arm(client.level != null &&
                client.player?.let { it.isAlive && !it.isRemoved } == true && client.connection?.connection?.isConnected == true)) {
            armedWorld = if (controller.armed) client.level else null
            armedPlayer = if (controller.armed) client.player else null
            armedConnection = if (controller.armed) client.connection?.connection else null
            notice(if (controller.armed) "armed for next supported screen (Opening onward)" else "preparation canceled")
        }
    }
    @JvmStatic fun opening(screen: Screen?) {
        if (controller.armed && !sameArmedEnvironment()) { reset(); notice("preparation canceled: environment changed") }
        if (controller.ownerScreen !== screen) finishOwner("screen_replaced")
        if (screen == null) { reset(); return }
        val wasArmed = controller.armed
        val kind = when {
            !NativeScreenLifecycle.mayAttach(screen) -> null
            screen is LatticeInventoryScreen && screen.diagnosticEligible() -> LayoutKind.BACKPACK
            screen is AbstractContainerScreen<*> && screen.menu !is InventoryMenu && screen !is CreativeModeInventoryScreen -> LayoutKind.SHARED_OVERLAY
            else -> null
        }
        controller.opening(screen, kind, (screen as? LatticeInventoryScreen)?.preparationRecorder())
        if (wasArmed && controller.current(screen) != null) captureRecordingEnvironment()
        armedWorld = null; armedPlayer = null; armedConnection = null
        controller.current(screen)?.let { bind(screen, it) }
        if (wasArmed) notice(if (kind == null) "preparation canceled: unsupported screen" else "recording from LOWEST Opening hook; earlier work excluded")
    }
    private fun bind(screen: Screen, measurement: UiPerformanceMeasurement) {
        ClientUiDiagnostics.attach(screen, measurement) {
            val client = Minecraft.getInstance()
            controller.current(screen) === measurement && sameRecordingEnvironment() &&
                (screen !is AbstractContainerScreen<*> || client.player?.containerMenu === screen.menu) &&
                (screen !is LatticeInventoryScreen || screen.diagnosticEligible()) &&
                NativeScreenLifecycle.mayAttach(screen) && (client.screen === screen || controller.isInitializing(screen))
        }
    }
    internal fun attach(screen: Screen, fallback: UiPerformanceMeasurement): UiPerformanceMeasurement {
        val measurement = controller.adopt(screen, fallback)
        if (measurement.isRecording) { bind(screen, measurement); measurement.event(UiDiagnosticEvent.HOST_ATTACH) }
        return measurement
    }
    internal fun toggle(screen: Screen, measurement: UiPerformanceMeasurement, dimensions: UiMeasurementDimensions,
        metrics: com.nullsora.latticeui.layout.LayoutMetrics, visible: Int, mode: com.nullsora.latticeui.layout.LayoutMode): UiMeasurementToggle {
        if (!controller.press()) return UiMeasurementToggle.HELD
        measurement.releaseToggle()
        val result = measurement.toggle(dimensions, metrics, visible, mode)
        if (measurement.isRecording) { controller.own(screen, measurement); captureRecordingEnvironment(); bind(screen, measurement) }
        else { controller.clear("F8_stopped"); clearRecordingEnvironment() }
        return result
    }
    @JvmStatic fun release() { controller.release() }
    @JvmStatic fun initPre(screen: Screen) { controller.initPre(screen) }
    @JvmStatic fun initPost(screen: Screen) {
        val available = if (screen is LatticeInventoryScreen) screen.diagnosticInitialized() else SharedOverlayHost.find(screen) != null
        val wasRecording = controller.current(screen) != null
        controller.initPost(screen, available, SharedOverlayHost.hasPendingInitialization(screen))
        if (wasRecording && controller.current(screen) == null) notice("recording stopped: unsupported or incomplete initialization")
    }
    internal fun beginHostAttach(screen: Screen) = controller.current(screen)?.begin(UiMeasurementStage.HOST_ATTACH_WORK)
    internal fun endHostAttach(screen: Screen, span: UiMeasurementSpan?, attached: Boolean) {
        controller.current(screen)?.end(span)
        if (attached) controller.hostAttached(screen)
    }
    @JvmStatic fun closing(screen: Screen) {
        if (controller.ownerScreen === screen) { finishOwner("screen_closing"); controller.clear("screen_closing") }
        if (controller.ownerScreen == null) clearRecordingEnvironment()
    }
    @JvmStatic fun tick() {
        val client = Minecraft.getInstance()
        val owner = controller.ownerScreen
        val environmentCurrent = client.level != null && client.player != null && client.connection?.connection?.isConnected == true &&
            (!controller.armed || sameArmedEnvironment()) && (owner == null || sameRecordingEnvironment())
        val wasRecording = owner?.let { controller.current(it) != null } == true
        if (!environmentCurrent || owner != null && client.screen !== owner) finishOwner("environment_or_screen_lost")
        controller.poll(client.screen, environmentCurrent, owner?.let(SharedOverlayHost::hasPendingInitialization) == true)
        if (wasRecording && controller.ownerScreen == null && environmentCurrent && client.screen === owner)
            notice("recording stopped: initialization failed or retired")
        if (controller.ownerScreen == null) clearRecordingEnvironment()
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
        when (val screen = controller.ownerScreen) {
            is LatticeInventoryScreen -> screen.finishDiagnosticRecording(reason)
            null -> Unit
            else -> SharedOverlayHost.find(screen)?.finishDiagnosticRecording(reason)
        }
    }
    @JvmStatic fun reset() {
        finishOwner("environment_lost"); controller.reset(); clearRecordingEnvironment()
        armedWorld = null; armedPlayer = null; armedConnection = null
    }
}
