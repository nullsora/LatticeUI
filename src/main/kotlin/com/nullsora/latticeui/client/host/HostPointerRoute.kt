package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.client.editing.ManagementPanel
import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement

/** The two native adapters have different fallback paths. Resolve the common surfaces and
 * outstanding captures before either adapter asks a provider or native screen to handle input. */
internal class HostPointerRoute(
    private val bar: HostTaskbar,
    private val panel: ManagementPanel,
    private val tabs: CarriedTabHost,
    private val pressTitle: (Double, Double, Int) -> Boolean,
    private val pressTab: (Double, Double, Int) -> Boolean,
    private val releaseControl: (Double, Double, Int) -> Boolean,
) {
    fun press(x: Double, y: Double, button: Int): Boolean =
        tabs.pageSurface.keepCapture(button) || bar.press(x, y, button) ||
            pressTitle(x, y, button) || pressTab(x, y, button) || tabs.pageSurface.press(x, y, button)

    /** A captured release may cancel its action but cannot fall through. */
    fun release(x: Double, y: Double, button: Int, panelRelease: () -> Unit): Boolean = when {
        ClientModuleInputRetirement.consumeMouseRelease(button) || releaseControl(x, y, button) -> true
        panel.hasPointerCapture || panel.awaitingRelease(button) -> { panelRelease(); true }
        else -> tabs.controls.release(x, y, button)
    }

    fun drag(x: Double, y: Double, button: Int, panelDrag: () -> Unit): Boolean = when {
        ClientModuleInputRetirement.isRetiredMouse(button) || tabs.pageSurface.dragging(button) -> true
        panel.hasPointerCapture || panel.awaitingRelease(button) -> { panelDrag(); true }
        else -> tabs.controls.drag(x, y, button)
    }
}
