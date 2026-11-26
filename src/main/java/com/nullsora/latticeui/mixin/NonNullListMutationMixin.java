package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.shared.menu.GuardedCellList;
import net.minecraft.core.NonNullList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Observe mutation before it reaches the backing storage, including direct public list writes. */
@Mixin(NonNullList.class)
public abstract class NonNullListMutationMixin<E> implements GuardedCellList<E> {
    @Shadow @Final private E defaultValue;
    @Shadow public abstract E get(int index);
    @Shadow public abstract int size();
    @Unique private Guard<E> latticeui$guard;

    @Override public void latticeui$guard(Guard<E> guard) {
        if (latticeui$guard != null) throw new IllegalStateException("Native cell list already guarded");
        latticeui$guard = guard;
    }

    @Override public boolean latticeui$isGuarded() { return latticeui$guard != null; }

    @Inject(method = "set", at = @At(value = "INVOKE", target = "Ljava/util/List;set(ILjava/lang/Object;)Ljava/lang/Object;"))
    private void latticeui$beforeSet(int index, E replacement, CallbackInfoReturnable<E> cir) {
        if (latticeui$guard != null && index >= 0 && index < size() && get(index) != replacement) {
            latticeui$guard.beforeChange(index, replacement);
        }
    }

    @Inject(method = "add", at = @At(value = "INVOKE", target = "Ljava/util/List;add(ILjava/lang/Object;)V"))
    private void latticeui$beforeAdd(int index, E replacement, CallbackInfo ci) {
        if (latticeui$guard != null && defaultValue == null && index >= 0 && index <= size()) {
            latticeui$guard.beforeChange(index, null);
        }
    }

    @Inject(method = "remove", at = @At(value = "INVOKE", target = "Ljava/util/List;remove(I)Ljava/lang/Object;"))
    private void latticeui$beforeRemove(int index, CallbackInfoReturnable<E> cir) {
        if (latticeui$guard != null && defaultValue == null && index >= 0 && index < size()) {
            latticeui$guard.beforeChange(index, null);
        }
    }
}
