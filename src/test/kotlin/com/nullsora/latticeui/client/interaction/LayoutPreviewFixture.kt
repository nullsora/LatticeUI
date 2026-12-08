package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.layout.LayoutMode
import com.nullsora.latticeui.layout.LayoutSession
import java.util.WeakHashMap

/** Coordinate shorthand for tests that arrange committed or preview geometry without a native host. */
private data class Grab(val x: Double, val y: Double)
private val grabs = WeakHashMap<LayoutSession, Grab>()

internal fun LayoutSession.mouseClicked(x: Double, y: Double, button: Int): Boolean {
    if (hasInputCapture) return true
    if (button != 0 || isClosed || mode != LayoutMode.EDIT) return false
    val target = visibleModuleViews.lastOrNull { it.displayBounds?.contains(x, y) == true } ?: return false
    val bounds = requireNotNull(target.displayBounds)
    if (!beginEditPreview(target.instanceId)) return false
    synchronized(grabs) { grabs[this] = Grab(x - bounds.left, y - bounds.top) }
    return true
}

internal fun LayoutSession.mouseDragged(x: Double, y: Double, button: Int): Boolean {
    val grab = synchronized(grabs) { grabs[this] } ?: return false
    if (!hasInputCapture) return false
    if (button == 0) moveEditPreview(x - grab.x, y - grab.y)
    return true
}

internal fun LayoutSession.mouseReleased(x: Double, y: Double, button: Int): Boolean {
    val grab = synchronized(grabs) { if (button == 0) grabs.remove(this) else grabs[this] } ?: return false
    if (!hasInputCapture) return false
    if (button == 0) commitEditPreview(x - grab.x, y - grab.y)
    return true
}
