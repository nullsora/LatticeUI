package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect

/** Keep the transient edit-rejection prompt off the movable, always-available control buttons. */
internal fun inventoryEditWarningBounds(width: Int, height: Int, bottomInset: Int, controls: UiRect?): UiRect {
    val bannerWidth = (width.coerceAtMost(260) - 2).coerceAtLeast(0).toDouble()
    val lower = UiRect(2.0, (height - 38 - bottomInset).coerceAtLeast(0).toDouble(), bannerWidth, 14.0)
    if (controls == null || !lower.intersects(controls)) return lower
    val upper = UiRect(2.0, 2.0, bannerWidth, 14.0)
    return if (upper.intersects(controls)) lower else upper
}
