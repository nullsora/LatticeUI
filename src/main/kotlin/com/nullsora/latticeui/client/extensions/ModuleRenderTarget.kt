package com.nullsora.latticeui.client.extensions

import com.nullsora.latticeui.api.client.inventory.ModuleSlotControl
import com.nullsora.latticeui.client.rendering.ModuleHoverFrame
import com.nullsora.latticeui.layout.UiRect
import com.nullsora.latticeui.shared.geometry.UiSurface
import net.minecraft.client.gui.GuiGraphics

/** Narrow GPU adapter seam; the runtime and provider callbacks remain the same in headless tests. */
internal interface ModuleRenderTarget {
    fun content(bounds: UiRect, draw: (() -> GuiGraphics) -> Unit)
    fun inventoryHover(bounds: UiRect, anchor: UiRect, surface: UiSurface, draw: (() -> GuiGraphics) -> Unit) {}
    fun inventoryFrame(frame: ModuleHoverFrame, viewport: UiRect, slotBackgrounds: List<UiRect>) {}
    fun inventorySlotBackgrounds(graphics: () -> GuiGraphics, cells: List<UiRect>) {}
    fun inventorySlotControl(graphics: () -> GuiGraphics, x: Int, y: Int, control: ModuleSlotControl) {}
    fun tooltip(draw: (() -> GuiGraphics) -> Unit)
}

/** Fatal native adapter failure: unlike an ordinary provider failure, a corrupted frame
 * cannot safely continue. The runtime owns this classification, not GPU implementation. */
internal class ModuleRenderRestoreFailure(cause: Throwable) : RuntimeException(cause)
