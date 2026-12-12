package com.nullsora.latticeui.client.rendering
import com.nullsora.latticeui.shared.geometry.UiSurface

import com.mojang.blaze3d.vertex.PoseStack
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component

/** Pinned 1.21.1 method-origin offsets. Item +150 / count +200 remain inside each band. */
enum class NativeUiPath(val implicitZ: Int) { NONE(0), SLOT(100), ITEM(150), TOOLTIP(400), FLOATING(232), AVATAR(50) }

object UiLayers {
    @JvmStatic fun place(pose: PoseStack, surface: UiSurface, native: NativeUiPath) {
        if (surface == UiSurface.NATIVE_SOURCE_BACKGROUND) {
            require(native == NativeUiPath.NONE)
            return // Native background +0 precedes native slot +100 / item +150 / count +200.
        }
        require(surface.z in surface.layer.firstZ..surface.layer.lastZ)
        pose.translate(0.0f, 0.0f, surface.z - native.implicitZ - pose.last().pose().m32())
    }

    /** The rotated model needs depth on both sides of its centre, above the title backing. */
    internal fun placeTitleItem(pose: PoseStack, title: UiSurface, scale: Float) {
        val item = when (title) {
            UiSurface.MODULE_TITLE -> UiSurface.MODULE_TITLE_ITEM
            UiSurface.HOVER_TITLE -> UiSurface.HOVER_TITLE_ITEM
            UiSurface.MODULE_PREVIEW -> UiSurface.MODULE_PREVIEW_ITEM
            else -> error("Not a title surface: $title")
        }
        place(pose, item, NativeUiPath.NONE)
        pose.scale(scale, scale, scale)
        // Cancel renderItem's translation in the same scaled space in which it is applied.
        pose.translate(0f, 0f, -NativeUiPath.ITEM.implicitZ.toFloat())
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
    fun render(gui: GuiGraphics): Boolean {
        val candidate = take() ?: return false
        UiLayers.render(gui, UiSurface.TOOLTIP, NativeUiPath.TOOLTIP, candidate.draw)
        return true
    }
}
