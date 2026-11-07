package com.nullsora.latticeui.client.host
import com.nullsora.latticeui.client.diagnostics.UiMeasurementDimensions
import com.nullsora.latticeui.client.diagnostics.UiPerformanceMeasurement
import com.nullsora.latticeui.client.diagnostics.UiPerformanceRecording
import com.nullsora.latticeui.client.diagnostics.UiRecordingHost
import com.nullsora.latticeui.client.session.NativeScreenLifecycle

import com.nullsora.latticeui.api.LayoutKind
import com.nullsora.latticeui.layout.LayoutMetrics
import com.nullsora.latticeui.layout.LayoutMode
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen
import net.minecraft.world.inventory.InventoryMenu
import org.lwjgl.glfw.GLFW

/** Native F8/Screen adapter. Only this adapter knows the two concrete recording hosts. */
object NativeUiDiagnostics {
    @JvmStatic fun rawKey(key: Int, action: Int) {
        if (!UiPerformanceRecording.enabled()) return
        if (key != GLFW.GLFW_KEY_F8) return
        if (action == GLFW.GLFW_RELEASE) UiPerformanceRecording.release()
        else if (action == GLFW.GLFW_PRESS) UiPerformanceRecording.prepare()
    }
    private fun describe(screen: Screen?): UiRecordingHost? {
        if (!UiPerformanceRecording.enabled()) return null
        screen ?: return null
        val kind = when {
            !NativeScreenLifecycle.mayAttach(screen) -> return null
            screen is LatticeInventoryScreen && screen.diagnosticEligible() -> LayoutKind.BACKPACK
            screen is AbstractContainerScreen<*> && screen.menu !is InventoryMenu && screen !is CreativeModeInventoryScreen -> LayoutKind.SHARED_OVERLAY
            else -> return null
        }
        return UiRecordingHost(screen, kind, (screen as? LatticeInventoryScreen)?.preparationRecorder(), {
            NativeScreenLifecycle.mayAttach(screen) &&
                Minecraft.getInstance().player?.containerMenu === screen.menu &&
                (screen !is LatticeInventoryScreen || screen.diagnosticEligible())
        }, { SharedOverlayHost.hasPendingInitialization(screen) }, { reason ->
            if (screen is LatticeInventoryScreen) screen.finishDiagnosticRecording(reason)
            else SharedOverlayHost.find(screen)?.finishDiagnosticRecording(reason)
        })
    }
    @JvmStatic fun opening(screen: Screen?) = UiPerformanceRecording.opening(screen, describe(screen))
    @JvmStatic fun initPost(screen: Screen) = UiPerformanceRecording.initPost(screen,
        if (screen is LatticeInventoryScreen) screen.diagnosticInitialized() else SharedOverlayHost.find(screen) != null,
        SharedOverlayHost.hasPendingInitialization(screen))
    internal fun attach(screen: Screen, fallback: UiPerformanceMeasurement) = UiPerformanceRecording.attach(screen, fallback, describe(screen))
    internal fun toggle(screen: Screen, measurement: UiPerformanceMeasurement, dimensions: UiMeasurementDimensions,
        metrics: LayoutMetrics, visible: Int, mode: LayoutMode) =
        UiPerformanceRecording.toggle(screen, measurement, dimensions, metrics, visible, mode, describe(screen))
}
