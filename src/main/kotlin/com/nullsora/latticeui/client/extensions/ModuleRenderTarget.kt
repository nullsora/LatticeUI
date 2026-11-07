package com.nullsora.latticeui.client.extensions

import com.nullsora.latticeui.layout.UiRect
import net.minecraft.client.gui.GuiGraphics

/** Narrow GPU adapter seam; the runtime and provider callbacks remain the same in headless tests. */
internal interface ModuleRenderTarget {
    fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit)
    fun tooltip(draw: (() -> GuiGraphics) -> Unit)
}

/** Fatal native adapter failure: unlike an ordinary provider failure, a corrupted frame
 * cannot safely continue. The runtime owns this classification, not GPU implementation. */
internal class ModuleRenderRestoreFailure(cause: Throwable) : RuntimeException(cause)
