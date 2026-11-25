package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.nullsora.latticeui.client.session.NativeScreenLifecycle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reposition overrides can bypass Init.Post for an initialized parent. Observe the actual result. */
@Mixin(Minecraft.class)
public abstract class ClientScreenLifecycleMixin {
    @WrapOperation(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/Screen;removed()V"), require = 1, allow = 1)
    private void latticeui$screenDeparting(Screen old, Operation<Void> original, @Local(argsOnly = true) Screen next) {
        // NeoForge has overwritten the argument with Opening's final, non-canceled destination.
        NativeScreenLifecycle.removing(old, next, () -> original.call(old));
    }

    @Inject(method = "setScreen", at = @At("RETURN"))
    private void latticeui$screenInstalled(Screen requested, CallbackInfo ci) {
        NativeScreenLifecycle.installed();
    }
}
