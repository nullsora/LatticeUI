package com.nullsora.latticeui.client.extensions

import com.nullsora.latticeui.api.client.inventory.ModuleInventoryAxis
import com.nullsora.latticeui.api.client.inventory.ModuleInventoryHoverArea
import com.nullsora.latticeui.layout.UiRect

internal data class ModuleInventoryHoverHost(
    val viewport: UiRect,
    val protectedAreas: List<UiRect>,
    val mouseX: Double,
    val mouseY: Double,
    val gesture: Boolean,
    /** Last resolved title geometry, not a callback that recomputes pointer ownership. */
    val titleBounds: (String) -> UiRect? = { null },
    val pinnedInstance: String? = null,
)

internal data class InventoryHoverPlacement(val area: ModuleInventoryHoverArea, val anchor: UiRect) {
    private val horizontal = area.axis == ModuleInventoryAxis.HORIZONTAL
    val localBounds = UiRect(area.x.toDouble(), area.y.toDouble(), area.width.toDouble(), area.height.toDouble())
    val bounds = localBounds.translated(anchor.left, anchor.top)
    val body = if (horizontal)
        UiRect(anchor.left, minOf(anchor.top, bounds.top), anchor.width, anchor.height + bounds.height)
    else UiRect(minOf(anchor.left, bounds.left), anchor.top, anchor.width + bounds.width, anchor.height)

    val localStockBounds: UiRect
        get() {
            val depth = area.lines * PITCH
            return if (horizontal) {
                localBounds.copy(top = if (area.forward) localBounds.top else localBounds.bottom - depth, height = depth)
            } else {
                localBounds.copy(left = if (area.forward) localBounds.left else localBounds.right - depth, width = depth)
            }
        }

    fun fits(host: ModuleInventoryHoverHost): Boolean =
        host.viewport.encloses(body) && host.protectedAreas.none(body::intersects)

    fun fitsAt(anchor: UiRect?, host: ModuleInventoryHoverHost): Boolean = this.anchor == anchor && fits(host)

    companion object {
        private const val PITCH = 18.0

        fun fit(anchor: UiRect, host: ModuleInventoryHoverHost, axis: ModuleInventoryAxis, lines: Int,
                controls: Boolean, capacity: Int): InventoryHoverPlacement? {
            val horizontal = axis == ModuleInventoryAxis.HORIZONTAL
            val longEdge = if (horizontal) anchor.width else anchor.height
            val thickness = if (horizontal) anchor.height else anchor.width
            if (thickness != PITCH || longEdge < PITCH || longEdge % PITCH != 0.0 ||
                !host.viewport.encloses(anchor)) return null

            val stripSlots = (longEdge / PITCH).toInt()
            val desiredLines = lines.coerceIn(0, ((capacity - stripSlots).coerceAtLeast(0) / stripSlots))
            val desiredTracks = desiredLines + if (controls) 1 else 0
            fun placement(count: Int, forward: Boolean, showControls: Boolean): InventoryHoverPlacement {
                val depth = (count + if (showControls) 1 else 0) * PITCH.toInt()
                val offset = if (forward) PITCH.toInt() else -depth
                val area = if (horizontal)
                    ModuleInventoryHoverArea(axis, 0, offset, longEdge.toInt(), depth, count, forward, showControls)
                else ModuleInventoryHoverArea(axis, offset, 0, depth, longEdge.toInt(), count, forward, showControls)
                return InventoryHoverPlacement(area, anchor)
            }

            fun available(forward: Boolean): Int {
                var tracks = 0
                while (tracks < desiredTracks && placement(tracks + 1, forward, false).fits(host)) tracks++
                return tracks
            }

            val forwardTracks = available(true)
            val backwardTracks = available(false)
            val forward = forwardTracks >= backwardTracks
            val tracks = maxOf(forwardTracks, backwardTracks)
            if (tracks == 0) return null
            // Leave at least one real overflow line when only one track fits.
            val showControls = controls && (tracks > 1 || desiredLines == 0)
            return placement(minOf(desiredLines, tracks - if (showControls) 1 else 0), forward, showControls)
        }
    }
}

internal fun UiRect.encloses(other: UiRect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom
