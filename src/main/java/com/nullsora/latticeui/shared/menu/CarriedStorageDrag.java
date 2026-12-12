package com.nullsora.latticeui.shared.menu;

import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/** Native drag limits for a qualified carried storage cell, shared by execution and preview. */
public final class CarriedStorageDrag {
    private CarriedStorageDrag() {}

    public static boolean canDistribute(Slot slot, ItemStack cursor) {
        ItemStack stock = slot.getItem();
        return !cursor.isEmpty() && (stock.isEmpty() || ItemStack.isSameItemSameComponents(stock, cursor))
            && stock.getCount() < slot.getMaxStackSize(cursor);
    }

    public static int additional(Slot slot, ItemStack cursor, int proposed) {
        // Clamp before native code adds the slot count; an upgraded slot can hold up to Integer.MAX_VALUE.
        return Math.min(proposed, Math.max(0, slot.getMaxStackSize(cursor) - slot.getItem().getCount()));
    }
}
