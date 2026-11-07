package com.nullsora.latticeui.client.host

import com.nullsora.latticeui.layout.UiRect

/** Native Screen region inference and bounds checks before entering protection persistence. */
internal object NativeProtectionRegions {
    /** Independent native regions: the gap between book and container is not protected. */
    fun sharedOverlayProtectedRegions(body: UiRect, book: UiRect?, tabs: List<UiRect?>): Map<String, UiRect> =
        linkedMapOf("body" to body).apply {
            if (book != null) {
                put("recipe_book", book)
                tabs.forEachIndexed { index, bounds -> if (bounds != null) put("recipe_tabs:$index", bounds) }
            }
        }

    /** Respect the protection format's geometry bounds before calling its strict session API. */
    fun supportedSharedOverlayGeometry(body: UiRect, regions: Map<String, UiRect> = emptyMap()): Boolean {
        fun valid(rect: UiRect): Boolean = rect.left.isFinite() && rect.top.isFinite() &&
            rect.left in -1_000_000.0..1_000_000.0 && rect.top in -1_000_000.0..1_000_000.0 &&
            rect.width > 0 && rect.width <= 4096 && rect.height > 0 && rect.height <= 4096 &&
            rect.right.isFinite() && rect.bottom.isFinite()
        return valid(body) && (regions.keys + "body").size <= 128 && regions.values.all {
            valid(it) && valid(it.translated(-body.left, -body.top))
        }
    }
}
