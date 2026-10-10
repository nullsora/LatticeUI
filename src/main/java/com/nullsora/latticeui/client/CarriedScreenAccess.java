package com.nullsora.latticeui.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.inventory.Slot;

/** Native Screen bridge for both carried hosts, deliberately outside the reserved Mixin package. */
public interface CarriedScreenAccess {
    void latticeui$cancelSharedGesture();
    boolean latticeui$sharedGestureActive();
    void latticeui$clearSharedFocus();
    void latticeui$clearSharedHover();
    boolean latticeui$sharedMayEnroll(Slot slot);
    boolean latticeui$sharedEnrolled(Slot slot);
    void latticeui$addSharedWidget(Button button);
    void latticeui$removeSharedWidget(Button button);
    void latticeui$renderSharedSlotsAndCursor(GuiGraphics gui, int x, int y, float partialTick, Runnable foreground, boolean drawCursor);
    void latticeui$renderExternalSlots(GuiGraphics gui, int x, int y, float partialTick);
    void latticeui$sharedReleaseCursorSettled();
}
