package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.nullsora.latticeui.client.CreativeInventorySlotSelection;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Private vanilla INVENTORY-tab loop bound; the selection policy and tests live in Kotlin. */
@Mixin(CreativeModeInventoryScreen.class)
public abstract class CreativeInventorySlotCountMixin {
    @ModifyExpressionValue(method = "selectTab(Lnet/minecraft/world/item/CreativeModeTab;)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;size()I", ordinal = 0))
    private int latticeui$onlyNativeInventorySlots(int original) {
        var player = Minecraft.getInstance().player;
        return player == null ? original :
            CreativeInventorySlotSelection.slotCountForInventoryTab(player.inventoryMenu, original);
    }
}
