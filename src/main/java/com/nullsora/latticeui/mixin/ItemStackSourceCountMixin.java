package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Only registered active ender sources have a rule; ordinary item stacks are untouched. */
@Mixin(ItemStack.class)
public abstract class ItemStackSourceCountMixin {
    @Inject(method = "setCount", at = @At("HEAD"))
    private void latticeui$beforeCount(int count, CallbackInfo ci) {
        CarriedContainerAccess.beforeSourceCountChange((ItemStack)(Object)this, count);
    }
}
