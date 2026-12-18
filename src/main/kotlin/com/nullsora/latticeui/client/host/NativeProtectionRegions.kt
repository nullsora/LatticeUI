package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.protection.ScreenProtectionLimits

/** Native Screen region inference and bounds checks before entering protection persistence. */
internal object NativeProtectionRegions {
    /** Independent native regions: the gap between book and container is not protected. */
    fun sharedOverlayProtectedRegions(body: UiRect, book: UiRect?, tabs: List<UiRect?>): Map<String, UiRect> {
        if (book == null) return java.util.Collections.singletonMap("body", body)
        return linkedMapOf("body" to body, "recipe_book" to book).apply {
            tabs.forEachIndexed { index, bounds -> if (bounds != null) put("recipe_tabs:$index", bounds) }
        }
    }

    /** Respect the protection format's geometry bounds before calling its strict session API. */
    fun supportedSharedOverlayGeometry(body: UiRect, regions: Map<String, UiRect> = emptyMap()): Boolean {
        if (!ScreenProtectionLimits.validRect(body)) return false
        if (regions.isEmpty() || regions.size == 1 && regions["body"] === body) return true
        val count = regions.size + if ("body" in regions) 0 else 1
        if (count > ScreenProtectionLimits.MAX_REGIONS) return false
        // This is also a per-input check. No temporary key set or translated rectangle;
        // once valid, only the origin can exceed the limits after translation.
        return regions.values.all {
            it === body || ScreenProtectionLimits.validRect(it) &&
                it.left - body.left in -1_000_000.0..1_000_000.0 &&
                it.top - body.top in -1_000_000.0..1_000_000.0
        }
    }
}
