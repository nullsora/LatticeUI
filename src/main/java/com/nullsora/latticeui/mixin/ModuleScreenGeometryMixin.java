package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nullsora.latticeui.client.host.HostViewport;
import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Reposition overrides may bypass Init.Pre; cancel before native geometry changes, not in render. */
@Mixin(Screen.class)
public abstract class ModuleScreenGeometryMixin {
    // Both entry points assign Screen.height before invoking native init/repositionElements.
    // Do not change the Window: drawing, mouse scaling and the strip use full GUI coordinates.
    @WrapMethod(method = {"init(Lnet/minecraft/client/Minecraft;II)V", "resize(Lnet/minecraft/client/Minecraft;II)V"},
        require = 2, allow = 2)
    private void latticeui$viewport(Minecraft client, int width, int height, Operation<Void> original) {
        if ((Object) this instanceof AbstractContainerScreen<?> container) {
            HostViewport.layout(container, client, width, height, content -> original.call(client, width, content));
        } else {
            original.call(client, width, height);
        }
    }

    @Inject(method = {"init(Lnet/minecraft/client/Minecraft;II)V", "resize(Lnet/minecraft/client/Minecraft;II)V"},
        at = @At("HEAD"), require = 2, allow = 2)
    private void latticeui$moduleGeometry(Minecraft client, int width, int height, CallbackInfo ci) {
        if ((Object) this instanceof LatticeInventoryScreen inventory) inventory.moduleGeometryChanged();
        var overlay = SharedOverlayHost.find((Screen) (Object) this);
        if (overlay != null) overlay.moduleGeometryChanged();
    }
}
