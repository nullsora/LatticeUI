package com.nullsora.latticeui.client.modules

import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.GuiGraphics

/** Narrow GPU adapter seam; the runtime and provider callbacks remain the same in headless tests. */
internal interface ModuleRenderTarget {
    fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit)
    fun tooltip(draw: (() -> GuiGraphics) -> Unit)
}
