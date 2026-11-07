package com.nullsora.latticeui.client.rendering.extensions;

import net.minecraft.client.gui.navigation.ScreenRectangle;

/** Narrow native state adapter; never an extension interface. */
public interface ModuleGraphicsAccess {
    void latticeui$moduleClip(ScreenRectangle clip);
    void latticeui$restoreScissor();
    ScreenRectangle latticeui$currentScissor();
}
