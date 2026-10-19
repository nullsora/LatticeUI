package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.vertex.PoseStack
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component

/** Runtime semantic bands; never part of a layout file or an extension ABI. */
enum class UiLayer(val number: Int, val firstZ: Int, val lastZ: Int) {
    // L00 has no reserved absolute band: it keeps the native caller's origin.
    NATIVE(0, 0, 0),
    GRID(5, 1000, 1999),
    MODULE(10, 2000, 2999), EDIT(20, 3000, 3999), IN_PLACE(30, 4000, 4999),
    MANAGEMENT(40, 5000, 5999), POPUP(50, 6000, 6999), TOOLTIP(60, 7000, 7999), CURSOR(70, 8000, 8999),
}

/** Stable front order within a band, shared by drawing and pointer ownership. */
enum class UiSurface(val layer: UiLayer, val z: Int, val acceptsPointer: Boolean = false) {
    NATIVE_SOURCE_BACKGROUND(UiLayer.NATIVE, 0),
    GRID(UiLayer.GRID, 1000),
    MODULE(UiLayer.MODULE, 2000, true), SLOT(UiLayer.MODULE, 2200), AVATAR(UiLayer.MODULE, 2300),
    SLOT_HIGHLIGHT(UiLayer.MODULE, 2450), MODULE_LABEL(UiLayer.MODULE, 2500), CONTROLS(UiLayer.MODULE, 2600, true),
    MODULE_PREVIEW(UiLayer.EDIT, 3100), EDIT_OUTLINE(UiLayer.EDIT, 3200),
    PROTECTION(UiLayer.EDIT, 3300, true), IN_PLACE(UiLayer.IN_PLACE, 4000, true),
    MANAGEMENT(UiLayer.MANAGEMENT, 5200, true),
    BANNER(UiLayer.MANAGEMENT, 5500, true), POPUP(UiLayer.POPUP, 6000, true),
    TOOLTIP(UiLayer.TOOLTIP, 7000), CURSOR(UiLayer.CURSOR, 8200),
}

/** Pinned 1.21.1 method-origin offsets. Item +150 / count +200 remain inside each band. */
enum class NativeUiPath(val implicitZ: Int) { NONE(0), SLOT(100), TOOLTIP(400), FLOATING(232), AVATAR(50) }

internal data class UiSurfaceHit(val surface: UiSurface, val bounds: UiRect, val visible: Boolean = true)

object UiLayers {
    internal fun pointerOwner(x: Double, y: Double, hits: List<UiSurfaceHit>): UiSurface? = hits
        .filter { it.visible && it.surface.acceptsPointer && it.bounds.contains(x, y) }
        .maxByOrNull { it.surface.z }?.surface

    @JvmStatic fun place(pose: PoseStack, surface: UiSurface, native: NativeUiPath) {
        if (surface == UiSurface.NATIVE_SOURCE_BACKGROUND) {
            require(native == NativeUiPath.NONE)
            return // Native background +0 precedes native slot +100 / item +150 / count +200.
        }
        require(surface.z in surface.layer.firstZ..surface.layer.lastZ)
        pose.translate(0.0f, 0.0f, surface.z - native.implicitZ - pose.last().pose().m32())
    }

    /** Absolute GUI Z, not an addition to whichever native/overlay pose called us. A stage
     * submits all its batches before its pose or the caller's scissor can be retired. */
    @JvmStatic fun render(gui: GuiGraphics, surface: UiSurface, native: NativeUiPath, draw: Runnable) {
        gui.flush()
        gui.pose().pushPose()
        try {
            place(gui.pose(), surface, native)
            draw.run()
        } finally {
            try { gui.flush() } finally { gui.pose().popPose() }
        }
    }
}

/** A native tooltip is staged, not redrawn. Its owner is revalidated after all management
 * surfaces exist, before the sole cursor tail. A newer valid hover replaces the old one. */
internal class UiTooltipQueue {
    class Candidate(val lines: List<Component>?, val valid: () -> Boolean, val draw: Runnable)
    private var pending: Candidate? = null
    fun clear() { pending = null }
    fun enqueue(valid: () -> Boolean, draw: Runnable) {
        if (valid()) pending = Candidate(null, valid, draw)
    }
    fun enqueue(lines: List<Component>, valid: () -> Boolean, draw: Runnable) {
        if (lines.isNotEmpty() && valid()) pending = Candidate(lines.toList(), valid, draw)
    }
    fun take(): Candidate? {
        val candidate = pending
        pending = null
        return candidate?.takeIf { it.valid() }
    }
    fun render(gui: GuiGraphics) {
        val candidate = take() ?: return
        UiLayers.render(gui, UiSurface.TOOLTIP, NativeUiPath.TOOLTIP, candidate.draw)
    }
}
