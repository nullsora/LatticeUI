package com.nullsora.latticeui.api.client

import com.nullsora.latticeui.api.LayoutKind
import net.minecraft.client.gui.screens.Screen

/**
 * Passive, client-only presentation of an already-attached host. Null for another/currently absent
 * Screen, a retired or non-live host, off-owner-thread reads, or a disabled shared overlay.
 * Never creates a host, probes extensions or solves a layout; not inventory or input permission.
 */
object ClientHostPresentation {
    private var read: (Screen) -> LayoutKind? = { null }
    @JvmStatic fun activeKind(screen: Screen): LayoutKind? = read(screen)
    internal fun install(reader: (Screen) -> LayoutKind?) { read = reader }
}
