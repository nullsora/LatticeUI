package com.nullsora.latticeui.api.client

import net.minecraft.client.gui.screens.Screen

/** Immutable screen-absolute GUI coordinates. Presentation only, never an inventory capability. */
data class HostGuiRect(val x: Double, val y: Double, val width: Double, val height: Double) {
    init { require(x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && width > 0 && height > 0 &&
        (x + width).isFinite() && (y + height).isFinite()) }
}

/** Client-only, passive view of an already-existing host. No registration, layout solve or probe. */
object ClientHostGeometry {
    private var read: (Screen) -> List<HostGuiRect> = { emptyList() }
    @JvmStatic fun occupiedAreas(screen: Screen): List<HostGuiRect> = read(screen)
    internal fun install(reader: (Screen) -> List<HostGuiRect>) { read = reader }
}

internal interface HostGeometryPublisher : AutoCloseable {
    fun publish(areas: List<HostGuiRect>)
}
