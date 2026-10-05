package com.nullsora.latticeui.server;

import net.minecraft.world.Container;

/** Pinned native backing; the shared overlay never reconstructs machine slots. */
public interface FurnaceContainerAccess {
    Container latticeui$furnaceContainer();
}
