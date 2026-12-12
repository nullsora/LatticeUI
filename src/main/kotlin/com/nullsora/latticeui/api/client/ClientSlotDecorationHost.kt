package com.nullsora.latticeui.api.client

import net.minecraft.client.gui.GuiGraphics
import net.minecraft.world.inventory.Slot

/** Projects a native foreground decoration onto a visible menu slot for the current frame.
 * The callback draws in the original menu coordinates at local Z zero. */
interface ClientSlotDecorationHost {
    fun renderSlotDecoration(gui: GuiGraphics, slot: Slot, draw: Runnable)
}
