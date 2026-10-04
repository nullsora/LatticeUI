package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.ChestCarriedContainerOverlay;
import com.nullsora.latticeui.client.ChestScreenInputAccess;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Set;

/** Thin adapters. Kotlin dispatch requires the exact ContainerScreen/ChestMenu host. */
@Mixin(AbstractContainerScreen.class)
public abstract class ChestScreenIntegrationMixin implements ChestScreenInputAccess {
    @Shadow protected boolean isQuickCrafting;
    @Shadow @Final protected Set<Slot> quickCraftSlots;
    @Shadow private Slot clickedSlot;
    @Shadow private Slot quickdropSlot;
    @Shadow private Slot lastClickSlot;
    @Shadow protected Slot hoveredSlot;
    @Shadow private Slot snapbackEnd;
    @Shadow private ItemStack draggingItem;
    @Shadow private ItemStack snapbackItem;
    @Shadow private ItemStack lastQuickMoved;
    @Shadow private boolean skipNextRelease;
    @Shadow private boolean doubleclick;
    @Shadow private long lastClickTime;

    @Override public void latticeui$cancelChestGesture() {
        isQuickCrafting = false;
        quickCraftSlots.clear();
        clickedSlot = quickdropSlot = lastClickSlot = hoveredSlot = snapbackEnd = null;
        draggingItem = snapbackItem = lastQuickMoved = ItemStack.EMPTY;
        skipNextRelease = true;
        doubleclick = false;
        lastClickTime = 0;
    }

    @Override public boolean latticeui$chestGestureActive() {
        return isQuickCrafting || clickedSlot != null || !draggingItem.isEmpty();
    }

    @WrapMethod(method = "render", require = 1, allow = 1)
    private void latticeui$render(GuiGraphics gui, int x, int y, float partialTick, Operation<Void> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay == null) { original.call(gui, x, y, partialTick); return; }
        overlay.beginRender();
        try { original.call(gui, x, y, partialTick); }
        finally { overlay.endRender(); }
    }

    // Wrap the two actual native render-loop calls, not all renderSlot/highlight invocations globally.
    @WrapOperation(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderSlot(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;)V"), require = 1, allow = 1)
    private void latticeui$slot(AbstractContainerScreen<?> screen, GuiGraphics gui, Slot slot, Operation<Void> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay == null) original.call(screen, gui, slot);
        else overlay.renderSlot(gui, slot, () -> { original.call(screen, gui, slot); });
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderSlotHighlight(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;IIF)V"), require = 1, allow = 1)
    private void latticeui$highlight(AbstractContainerScreen<?> screen, GuiGraphics gui, Slot slot, int x, int y,
                                     float partialTick, Operation<Void> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay == null) original.call(screen, gui, slot, x, y, partialTick);
        else overlay.renderSlot(gui, slot, () -> { original.call(screen, gui, slot, x, y, partialTick); });
    }

    @Inject(method = "hasClickedOutside", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$insideModule(double x, double y, int left, int top, int button, CallbackInfoReturnable<Boolean> cir) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null && overlay.moduleAt(x, y)) cir.setReturnValue(false);
    }

    @Inject(method = "slotClicked", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$click(Slot slot, int slotId, int button, ClickType type, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null && overlay.slotClicked(slot, slotId, button, type)) ci.cancel();
    }

    @WrapMethod(method = "mouseClicked", require = 1, allow = 1)
    private boolean latticeui$mouseClicked(double x, double y, int button, Operation<Boolean> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button) : overlay.nativeInput(() -> original.call(x, y, button));
    }

    @WrapMethod(method = "mouseDragged", require = 1, allow = 1)
    private boolean latticeui$mouseDragged(double x, double y, int button, double dx, double dy, Operation<Boolean> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button, dx, dy) : overlay.nativeInput(() -> original.call(x, y, button, dx, dy));
    }

    @WrapMethod(method = "mouseReleased", require = 1, allow = 1)
    private boolean latticeui$mouseReleased(double x, double y, int button, Operation<Boolean> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button) : overlay.nativeInput(() -> original.call(x, y, button));
    }

    @WrapMethod(method = "keyPressed", require = 1, allow = 1)
    private boolean latticeui$keyPressed(int keyCode, int scanCode, int modifiers, Operation<Boolean> original) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        return overlay == null ? original.call(keyCode, scanCode, modifiers) : overlay.nativeInput(() -> original.call(keyCode, scanCode, modifiers));
    }

    @Inject(method = {"onClose", "removed"}, at = @At("HEAD"), require = 2, allow = 2)
    private void latticeui$close(CallbackInfo ci) {
        ChestCarriedContainerOverlay.removed((Screen)(Object)this);
    }
}
