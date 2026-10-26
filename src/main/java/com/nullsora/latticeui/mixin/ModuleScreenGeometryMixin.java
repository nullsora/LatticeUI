package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reposition overrides may bypass Init.Pre; cancel before native geometry changes, not in render. */
@Mixin(Screen.class)
public abstract class ModuleScreenGeometryMixin {
    @Inject(method = {"init(Lnet/minecraft/client/Minecraft;II)V", "resize(Lnet/minecraft/client/Minecraft;II)V"},
        at = @At("HEAD"), require = 2, allow = 2)
    private void latticeui$moduleGeometry(Minecraft client, int width, int height, CallbackInfo ci) {
        if ((Object) this instanceof LatticeInventoryScreen inventory) inventory.moduleGeometryChanged();
        var overlay = SharedOverlayHost.find((Screen) (Object) this);
        if (overlay != null) overlay.moduleGeometryChanged();
    }
}
