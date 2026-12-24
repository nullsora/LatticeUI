package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.systems.RenderSystem
import com.nullsora.latticeui.layout.ModuleView
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.network.chat.Component
import org.lwjgl.opengl.GL11

/** The session supplies back-to-front order. Z bands order parts *within* a window only. */
internal object WindowComposition {
    fun draw(gui: GuiGraphics, windows: List<ModuleView>, drawWindow: (ModuleView) -> Unit) {
        compose(windows, {
            // Submit all buffered material types before retiring their depth. Keep colour: the next
            // translucent skin must blend over the completed items, labels and models underneath.
            gui.flush()
            RenderSystem.depthMask(true)
            RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX)
        }, drawWindow)
    }

    internal inline fun compose(windows: List<ModuleView>, boundary: () -> Unit, drawWindow: (ModuleView) -> Unit) {
        boundary() // Native screen / grid -> first window (or straight to the global surfaces).
        for (window in windows) {
            try { drawWindow(window) } finally { boundary() }
        }
    }

    /** A temporary inventory pane, unlike a floating title, never crosses a higher footprint. */
    fun exposed(windows: List<ModuleView>, id: String, x: Double, y: Double): Boolean =
        windows.lastOrNull { it.instanceId == id || it.displayBounds?.contains(x, y) == true }?.instanceId == id

    /** Draw in the current native/module/raised background stage, before the corresponding item. */
    fun source(gui: GuiGraphics, rect: UiRect) {
        val pose = gui.pose()
        pose.pushPose()
        try {
            pose.translate((rect.left - 1).toFloat(), (rect.top - 1).toFloat(), 0f)
            gui.fill(0, 0, 18, 18, 0xA080D998.toInt())
        } finally { pose.popPose() }
    }

    fun banners(gui: GuiGraphics, font: Font, width: Int, height: Int, recording: Boolean,
                notice: Component?, warningKey: String?) {
        UiLayers.render(gui, UiSurface.BANNER, NativeUiPath.NONE) {
            if (recording) {
                gui.fill(4, height - 17, 22, height - 3, 0xD0802424.toInt())
                gui.drawString(font, "REC", 5, height - 15, -1)
            }
            fun banner(top: Int, text: Component) {
                gui.fill(0, top, width, minOf(height, top + 19), 0xE0982929.toInt())
                ClientText.draw(gui, font, text, 6, top + 4, (width - 12).coerceAtLeast(0), -1)
            }
            notice?.let { banner((height - 38).coerceAtLeast(0), it) }
            warningKey?.let { banner((height - 19).coerceAtLeast(0), Component.translatable(it)) }
        }
    }
}
