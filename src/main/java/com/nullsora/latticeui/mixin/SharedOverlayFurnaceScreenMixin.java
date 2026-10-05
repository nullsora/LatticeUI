package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.client.SharedOverlayHost;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen;
import net.minecraft.client.gui.screens.recipebook.AbstractFurnaceRecipeBookComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adapts only methods overridden by Furnace; untouched hosts keep the original recipe-book path. */
@Mixin(AbstractFurnaceScreen.class)
public abstract class SharedOverlayFurnaceScreenMixin<T extends AbstractFurnaceMenu> extends AbstractContainerScreen<T> {
    protected SharedOverlayFurnaceScreenMixin(T menu, Inventory inventory, Component title) { super(menu, inventory, title); }

    @WrapMethod(method = "render", require = 1, allow = 1)
    private void latticeui$render(GuiGraphics gui, int x, int y, float partialTick, Operation<Void> original) {
        var overlay = SharedOverlayHost.find(this);
        original.call(gui, x, y, partialTick);
        if (overlay != null && SharedOverlayHost.find(this) == overlay) overlay.renderFurnaceOverlay(gui, x, y, partialTick);
    }

    @WrapMethod(method = "mouseClicked", require = 1, allow = 1)
    private boolean latticeui$press(double x, double y, int button, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        return overlay != null && overlay.bankSlotAt(x, y) ? super.mouseClicked(x, y, button) : original.call(x, y, button);
    }

    @WrapMethod(method = "keyPressed", require = 1, allow = 1)
    private boolean latticeui$key(int key, int scan, int modifiers, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        return overlay != null && overlay.bankAtPointer() ? super.keyPressed(key, scan, modifiers) : original.call(key, scan, modifiers);
    }

    @Inject(method = "hasClickedOutside", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$inside(double x, double y, int left, int top, int button, CallbackInfoReturnable<Boolean> cir) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.moduleAt(x, y)) cir.setReturnValue(false);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/recipebook/AbstractFurnaceRecipeBookComponent;renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIII)V"), require = 1, allow = 1)
    private void latticeui$tooltip(AbstractFurnaceRecipeBookComponent book, GuiGraphics gui, int left, int top, int x, int y, Operation<Void> original) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null || !overlay.blocksNativeTooltip()) original.call(book, gui, left, top, x, y);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractFurnaceScreen;renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V"), require = 1, allow = 1)
    private void latticeui$nativeTooltip(AbstractFurnaceScreen<?> screen, GuiGraphics gui, int x, int y, Operation<Void> original) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null || !overlay.nativeBodyHidden() && !overlay.bankAtPointer()) original.call(screen, gui, x, y);
    }
}
