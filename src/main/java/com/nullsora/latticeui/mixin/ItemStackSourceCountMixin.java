package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.FrozenSourceCarrier;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Live registrations and weak-owner frozen guards only; ordinary stacks are untouched. */
@Mixin(ItemStack.class)
public abstract class ItemStackSourceCountMixin implements FrozenSourceCarrier {
    @Unique private CarriedContainerAccess.FrozenSourceGuard latticeui$frozenSource;

    @Override public CarriedContainerAccess.FrozenSourceGuard latticeui$getFrozenSource() { return latticeui$frozenSource; }
    @Override public void latticeui$setFrozenSource(CarriedContainerAccess.FrozenSourceGuard guard) { latticeui$frozenSource = guard; }

    @Inject(method = "setCount", at = @At("HEAD"))
    private void latticeui$beforeCount(int count, CallbackInfo ci) {
        if (latticeui$frozenSource != null) latticeui$frozenSource.beforeCount(count);
        CarriedContainerAccess.beforeSourceCountChange((ItemStack)(Object)this, count);
    }
}
