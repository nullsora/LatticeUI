package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.ChestCarriedContainerOverlay;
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

    @Inject(method = "render", at = @At("HEAD"), require = 1, allow = 1)
    private void latticeui$renderStart(GuiGraphics gui, int x, int y, float partialTick, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null) overlay.beginRender();
    }

    @Inject(method = "render", at = @At("RETURN"), require = 1, allow = 1)
    private void latticeui$renderEnd(GuiGraphics gui, int x, int y, float partialTick, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null) overlay.endRender();
    }

    @Inject(method = "renderSlot", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$slotStart(GuiGraphics gui, Slot slot, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null && overlay.translateSlot(gui, slot)) ci.cancel();
    }

    // renderSlot has the quickcraft-single-slot early return and its ordinary return (1.21.1).
    @Inject(method = "renderSlot", at = @At("RETURN"), require = 2, allow = 2)
    private void latticeui$slotEnd(GuiGraphics gui, Slot slot, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null) overlay.finishSlot(gui, slot);
    }

    @Inject(method = "renderSlotHighlight(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;IIF)V",
        at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$highlightStart(GuiGraphics gui, Slot slot, int x, int y, float partialTick, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null && overlay.translateSlot(gui, slot)) ci.cancel();
    }

    @Inject(method = "renderSlotHighlight(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;IIF)V",
        at = @At("RETURN"), require = 1, allow = 1)
    private void latticeui$highlightEnd(GuiGraphics gui, Slot slot, int x, int y, float partialTick, CallbackInfo ci) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null) overlay.finishSlot(gui, slot);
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

    // Pinned native returns: mouseClicked=3, mouseDragged=1, mouseReleased=3.
    @Inject(method = {"mouseClicked", "mouseDragged", "mouseReleased"}, at = @At("RETURN"), require = 7, allow = 7)
    private void latticeui$inputEnd(CallbackInfoReturnable<Boolean> cir) {
        var overlay = ChestCarriedContainerOverlay.find((Screen)(Object)this);
        if (overlay != null) overlay.finishInput();
    }

    @Inject(method = {"onClose", "removed"}, at = @At("HEAD"), require = 2, allow = 2)
    private void latticeui$close(CallbackInfo ci) {
        ChestCarriedContainerOverlay.removed((Screen)(Object)this);
    }
}
