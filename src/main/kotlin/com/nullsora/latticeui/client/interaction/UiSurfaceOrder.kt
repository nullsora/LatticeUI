package com.nullsora.latticeui.client.interaction

import com.nullsora.latticeui.shared.geometry.UiSurface
import com.nullsora.latticeui.shared.geometry.UiSurfaceHit

/** Player pointer arbitration consumes effective surfaces, never GPU/native pose state. */
internal object UiSurfaceOrder {
    fun pointerOwner(x: Double, y: Double, hits: List<UiSurfaceHit>): UiSurface? = hits
        .filter { it.visible && it.surface.acceptsPointer && it.bounds.contains(x, y) }
        .maxByOrNull { it.surface.z }?.surface
}
