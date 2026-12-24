package com.nullsora.latticeui.client.rendering

import com.mojang.blaze3d.systems.RenderSystem
import com.nullsora.latticeui.client.rendering.extensions.ModuleGraphicsAccess
import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphics
import net.minecraft.client.gui.navigation.ScreenRectangle
import kotlin.math.roundToInt

/** A title pass and its tab contents share this scope. Keep GuiGraphics' integer stack intact. */
internal class TitleScissor(
    private val gui: GuiGraphics,
    private val scale: Double = Minecraft.getInstance().window.guiScale,
    private val height: Int = Minecraft.getInstance().window.height,
    private val enable: (Int, Int, Int, Int) -> Unit = RenderSystem::enableScissor,
) {
    private val host = gui as ModuleGraphicsAccess
    private var active: ScreenRectangle? = null

    fun clip(bounds: UiRect, draw: () -> Unit) {
        // Round shared edges once, after scaling. All rectangles here use GL's bottom-left origin.
        val left = (bounds.left * scale).roundToInt()
        val right = (bounds.right * scale).roundToInt()
        val top = (bounds.top * scale).roundToInt()
        val bottom = (bounds.bottom * scale).roundToInt()
        if (right <= left || bottom <= top) return
        val pixels = ScreenRectangle(left, height - bottom, right - left, bottom - top)
        val previous = active
        val parent = previous ?: host.`latticeui$currentScissor`()?.let {
            // Match GuiGraphics.applyScissor, including its truncation of native widths and heights.
            ScreenRectangle((it.left() * scale).toInt(), (height - it.bottom() * scale).toInt(),
                (it.width() * scale).toInt(), (it.height() * scale).toInt())
        }
        val effective = if (parent == null) pixels else parent.intersection(pixels) ?: return
        gui.flush()
        try {
            apply(effective)
            active = effective
            try { draw() } finally { gui.flush() }
        } finally {
            active = previous
            if (previous == null) host.`latticeui$restoreScissor`() else apply(previous)
        }
    }

    private fun apply(rect: ScreenRectangle) = enable(rect.left(), rect.top(), rect.width(), rect.height())
}
