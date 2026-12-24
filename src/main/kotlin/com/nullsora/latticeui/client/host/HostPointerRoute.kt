package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement
import com.nullsora.latticeui.client.interaction.NativePointerPress

/** The two native adapters have different fallback paths. Resolve the common surfaces and
 * outstanding captures before either adapter asks a provider or native screen to handle input. */
internal class HostPointerRoute(
    private val bar: HostTaskbar,
    private val panel: ManagementPanel,
    private val tabs: CarriedTabHost,
    private val pressTitle: (Double, Double, Int) -> Boolean,
    private val pressTab: (Double, Double, Int) -> Boolean,
    private val releaseControl: (Double, Double, Int) -> Boolean,
    private val nativePointer: NativePointerPress,
    private val nativeGestureActive: () -> Boolean,
    private val ownsPointer: (Double, Double) -> Boolean,
) {
    fun press(x: Double, y: Double, button: Int): Boolean {
        // No host surface may capture a second button and swallow vanilla's quick-craft
        // release. A physically released press can still be waiting in the native FIFO.
        if (nativeGestureActive() && ownsPointer(x, y)) {
            if (!nativePointer.awaitingRelease(button)) ClientModuleInputRetirement.retireMousePress(button)
            return true
        }
        if (panel.paletteOpen) {
            panel.ui.observePress(button)
            panel.mouseClicked(x, y, button)
            return true
        }
        return tabs.pageSurface.keepCapture(button) || bar.press(x, y, button) ||
            pressTitle(x, y, button) || pressTab(x, y, button) || tabs.pageSurface.press(x, y, button)
    }

    /** A captured release may cancel its action but cannot fall through. */
    fun release(x: Double, y: Double, button: Int, panelRelease: () -> Unit): Boolean = when {
        panel.paletteOpen -> { panel.mouseReleased(x, y, button); true }
        bar.release(x, y, button) -> true
        ClientModuleInputRetirement.consumeMouseRelease(button) || releaseControl(x, y, button) -> true
        panel.hasPointerCapture || panel.awaitingRelease(button) -> { panelRelease(); true }
        else -> tabs.controls.release(x, y, button)
    }

    fun drag(x: Double, y: Double, button: Int, panelDrag: () -> Unit): Boolean = when {
        panel.paletteOpen -> { panel.mouseDragged(x, y, button); true }
        bar.drag(x, y, button) -> true
        ClientModuleInputRetirement.isRetiredMouse(button) || tabs.pageSurface.dragging(button) -> true
        panel.hasPointerCapture || panel.awaitingRelease(button) -> { panelDrag(); true }
        else -> tabs.controls.drag(x, y, button)
    }
}
