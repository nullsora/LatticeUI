package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.layout.LayoutEditLease
import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession

/** One gesture owner per layout. Geometry, candidate validation and rollback stay in C5;
 * consumed secondary presses, matching releases and pointer grab offsets stay here. */
internal class ModuleEditingGesture(private val layout: LayoutSession) : LayoutEditLease {
    private var button: Int? = null
    private var dragging = false
    private var grabX = 0.0
    private var grabY = 0.0
    override val pending: Boolean get() = button != null
    override fun retire() { button = null; dragging = false }

    fun press(x: Double, y: Double, button: Int): Boolean {
        if (layout.hasInputConsumption) return true
        if (layout.isClosed || layout.mode != LayoutMode.EDIT) return false
        val target = layout.editTargetAt(x, y) ?: return false
        this.button = button
        if (button == 0) {
            grabX = x - target.bounds.left
            grabY = y - target.bounds.top
            dragging = layout.beginEditPreview(target.instance.instanceId)
        }
        return true
    }
    fun drag(x: Double, y: Double, button: Int): Boolean {
        if (!pending) return false
        if (dragging && this.button == button) layout.moveEditPreview(x - grabX, y - grabY)
        return true
    }
    fun release(x: Double, y: Double, button: Int): Boolean {
        if (!pending) return false
        if (this.button != button) return true
        if (dragging) layout.commitEditPreview(x - grabX, y - grabY)
        retire()
        return true
    }
}

private fun LayoutSession.gesture(): ModuleEditingGesture =
    (editLease as? ModuleEditingGesture) ?: ModuleEditingGesture(this).also { editLease = it }

internal fun LayoutSession.mouseClicked(x: Double, y: Double, button: Int) = gesture().press(x, y, button)
internal fun LayoutSession.mouseDragged(x: Double, y: Double, button: Int) = gesture().drag(x, y, button)
internal fun LayoutSession.mouseReleased(x: Double, y: Double, button: Int) = gesture().release(x, y, button)
