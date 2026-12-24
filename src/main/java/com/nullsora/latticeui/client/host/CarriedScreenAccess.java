package com.nullsora.latticeui.client.host;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.inventory.Slot;
import java.util.List;

/** Native Screen bridge for both carried hosts, deliberately outside the reserved Mixin package. */
public interface CarriedScreenAccess {
    void latticeui$cancelSharedGesture();
    boolean latticeui$sharedGestureActive();
    void latticeui$clearSharedFocus();
    void latticeui$clearSharedHover();
    boolean latticeui$sharedMayEnroll(Slot slot);
    boolean latticeui$sharedEnrolled(Slot slot);
    void latticeui$addSharedWidget(AbstractWidget widget);
    void latticeui$removeSharedWidget(AbstractWidget widget);
    void latticeui$renderUiCursor(GuiGraphics gui, int x, int y);
    void latticeui$renderExternalSlots(GuiGraphics gui, int x, int y, float partialTick, List<Slot> slots);
    void latticeui$sharedReleaseCursorSettled();
}
