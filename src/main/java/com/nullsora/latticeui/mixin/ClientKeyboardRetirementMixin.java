package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.extensions.ClientModuleInputRetirement;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Screen events cannot consume a held editor key once gameplay has no Screen. */
@Mixin(KeyboardHandler.class)
public abstract class ClientKeyboardRetirementMixin {
    @Shadow @Final private Minecraft minecraft;

    @Inject(method = "keyPress(JIIII)V", at = @At(value = "INVOKE",
        target = "Lcom/mojang/blaze3d/platform/InputConstants;getKey(II)Lcom/mojang/blaze3d/platform/InputConstants$Key;"),
        cancellable = true, require = 1, allow = 1)
    private void latticeui$beforeGameKey(long window, int key, int scanCode, int action, int modifiers, CallbackInfo ci) {
        // This is after GUI routing but before vanilla sets or clicks the mapping. Release
        // still reaches the raw event and clears retirement, even without a Screen.
        if (minecraft.screen == null && ClientModuleInputRetirement.blocksGameRepeat(key, scanCode, action)) ci.cancel();
    }
}
