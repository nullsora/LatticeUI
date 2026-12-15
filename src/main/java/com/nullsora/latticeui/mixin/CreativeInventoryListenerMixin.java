package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.actions.carried.CreativeSourceBaseline;
import net.minecraft.client.gui.screens.inventory.CreativeInventoryListener;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(CreativeInventoryListener.class)
public abstract class CreativeInventoryListenerMixin {
    @Inject(method = "slotChanged", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$initialEcho(AbstractContainerMenu menu, int index, ItemStack stack, CallbackInfo ci) {
        if (CreativeSourceBaseline.initialEcho(this, menu, index)) ci.cancel();
    }
}
