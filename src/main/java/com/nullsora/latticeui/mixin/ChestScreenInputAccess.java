package com.nullsora.latticeui.mixin;

/** Private native gesture reset used only by the transient chest prototype. */
public interface ChestScreenInputAccess {
    void latticeui$cancelChestGesture();
    boolean latticeui$chestGestureActive();
}
