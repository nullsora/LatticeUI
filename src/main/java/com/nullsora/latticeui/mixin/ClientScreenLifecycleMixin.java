package com.nullsora.latticeui.mixin;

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
    @Inject(method = "setScreen", at = @At("RETURN"))
    private void latticeui$screenInstalled(Screen requested, CallbackInfo ci) {
        NativeScreenLifecycle.installed();
    }
}
