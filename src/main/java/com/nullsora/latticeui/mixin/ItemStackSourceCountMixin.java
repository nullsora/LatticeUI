package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.api.server.carried.ServerSourceProof;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.nullsora.latticeui.shared.menu.FrozenSourceCarrier;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Live registrations and weak-owner frozen guards only; ordinary stacks are untouched. */
@Mixin(ItemStack.class)
public abstract class ItemStackSourceCountMixin implements FrozenSourceCarrier {
    @Unique private FrozenSourceCarrier.Guard latticeui$frozenSource;

    @Override public FrozenSourceCarrier.Guard latticeui$getFrozenSource() { return latticeui$frozenSource; }
    @Override public void latticeui$setFrozenSource(FrozenSourceCarrier.Guard guard) { latticeui$frozenSource = guard; }

    @Inject(method = "setCount", at = @At("HEAD"))
    private void latticeui$beforeCount(int count, CallbackInfo ci) {
        if (latticeui$frozenSource != null) latticeui$frozenSource.beforeCount(count);
        CarriedContainerAccess.beforeSourceCountChange((ItemStack)(Object)this, count);
    }

    @Inject(method = {"set", "remove"}, at = @At("HEAD"))
    private void latticeui$beforeComponent(CallbackInfoReturnable<?> ci) {
        ServerSourceProof.changing((ItemStack)(Object)this);
    }

    @Inject(method = {"applyComponents", "applyComponentsAndValidate"}, at = @At("HEAD"))
    private void latticeui$beforePatch(CallbackInfo ci) {
        ServerSourceProof.changing((ItemStack)(Object)this);
    }
}
