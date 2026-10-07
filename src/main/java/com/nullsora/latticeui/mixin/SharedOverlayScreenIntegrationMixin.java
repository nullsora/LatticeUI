package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.SharedOverlayHost;
import com.nullsora.latticeui.client.SharedOverlayScreenAccess;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Set;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.core.NonNullList;

/** Thin private-state adapters, active only for the attached public host. */
@Mixin(AbstractContainerScreen.class)
public abstract class SharedOverlayScreenIntegrationMixin extends Screen implements SharedOverlayScreenAccess {
    protected SharedOverlayScreenIntegrationMixin(Component title) { super(title); }
    @Shadow protected boolean isQuickCrafting;
    @Shadow @Final protected Set<Slot> quickCraftSlots;
    @Shadow private Slot clickedSlot;
    @Shadow private Slot quickdropSlot;
    @Shadow private Slot lastClickSlot;
    @Shadow protected Slot hoveredSlot;
    @Shadow private Slot snapbackEnd;
    @Shadow private int snapbackStartX;
    @Shadow private int snapbackStartY;
    @Shadow private long snapbackTime;
    @Shadow private ItemStack draggingItem;
    @Shadow private ItemStack snapbackItem;
    @Shadow private ItemStack lastQuickMoved;
    @Shadow private boolean skipNextRelease;
    @Shadow private boolean doubleclick;
    @Shadow private long lastClickTime;
    @Shadow private boolean isSplittingStack;
    @Shadow private int quickCraftingRemainder;
    @Shadow protected abstract void renderSlot(GuiGraphics gui, Slot slot);
    @Shadow protected abstract void renderSlotHighlight(GuiGraphics gui, Slot slot, int x, int y, float partialTick);
    @Shadow protected abstract void renderTooltip(GuiGraphics gui, int x, int y);
    @Invoker("renderFloatingItem")
    protected abstract void latticeui$sharedFloatingItem(GuiGraphics gui, ItemStack stack, int x, int y, String count);

    @Override public void latticeui$cancelSharedGesture() {
        isQuickCrafting = false;
        quickCraftSlots.clear();
        clickedSlot = quickdropSlot = lastClickSlot = hoveredSlot = snapbackEnd = null;
        draggingItem = snapbackItem = lastQuickMoved = ItemStack.EMPTY;
        skipNextRelease = true;
        doubleclick = false;
        lastClickTime = 0;
    }

    @Override public boolean latticeui$sharedGestureActive() {
        return isQuickCrafting || clickedSlot != null || !draggingItem.isEmpty();
    }

    @Override public void latticeui$clearSharedFocus() {
        clearFocus();
        setDragging(false);
        hoveredSlot = null;
    }
    @Override public void latticeui$clearSharedHover() { hoveredSlot = null; }
    @Override public void latticeui$sharedReleaseCursorSettled() {
        if (((AbstractContainerScreen<?>)(Object)this).getMenu().getCarried().isEmpty()) lastClickTime = 0L;
    }
    @Override public void latticeui$addSharedWidget(Button button) { addWidget(button); }
    @Override public void latticeui$removeSharedWidget(Button button) {
        if (getFocused() == button) { clearFocus(); setDragging(false); }
        removeWidget(button);
    }
    @Override public boolean latticeui$sharedMayEnroll(Slot slot) {
        var menu = ((AbstractContainerScreen<?>)(Object)this).getMenu();
        var carried = menu.getCarried();
        return isQuickCrafting && !carried.isEmpty() && carried.getCount() > quickCraftSlots.size()
            && AbstractContainerMenu.canItemQuickReplace(slot, carried, true)
            && slot.mayPlace(carried) && menu.canDragTo(slot);
    }
    @Override public boolean latticeui$sharedEnrolled(Slot slot) { return isQuickCrafting && quickCraftSlots.contains(slot); }

    /** Furnace-only deferred overlay pass. Native routines, native cursor/gesture fields;
     * never a second inventory/cursor or a copy of the native Screen's body/widgets. */
    @Override public void latticeui$renderSharedSlotsAndCursor(GuiGraphics gui, int x, int y, float partialTick, Runnable foreground, boolean drawCursor) {
        var screen = (AbstractContainerScreen<?>)(Object)this;
        var overlay = SharedOverlayHost.find(screen);
        if (overlay == null) return;
        gui.flush();
        gui.pose().pushPose();
        try {
            gui.pose().translate(screen.getGuiLeft(), screen.getGuiTop(), 0f);
            if (overlay.nativeBodyHidden() || hoveredSlot != null && overlay.isBankSlot(hoveredSlot)) hoveredSlot = null;
            for (var slot : overlay.externalSlots()) {
                if (!overlay.isBankSlot(slot) || !slot.isActive()) continue;
                overlay.renderSlot(gui, slot, () -> renderSlot(gui, slot));
                if (overlay.slotHit(slot, x, y)) {
                    hoveredSlot = slot;
                    overlay.renderSlot(gui, slot, () -> renderSlotHighlight(gui, slot, x, y, partialTick));
                }
            }
            foreground.run();
            if (drawCursor) {
            ItemStack stack = draggingItem.isEmpty() ? screen.getMenu().getCarried() : draggingItem;
            String count = null;
            if (!draggingItem.isEmpty() && isSplittingStack) stack = stack.copyWithCount(Mth.ceil(stack.getCount() / 2f));
            else if (isQuickCrafting && quickCraftSlots.size() > 1) {
                stack = stack.copyWithCount(quickCraftingRemainder);
                if (stack.isEmpty()) count = ChatFormatting.YELLOW + "0";
            }
            if (!stack.isEmpty() || count != null) {
                gui.pose().pushPose();
                try {
                    gui.pose().translate(overlay.cursorFraction(true, x), overlay.cursorFraction(false, y), 600f);
                    latticeui$sharedFloatingItem(gui, stack, x - screen.getGuiLeft() - 8,
                        y - screen.getGuiTop() - (draggingItem.isEmpty() ? 8 : 16), count);
                } finally { gui.pose().popPose(); }
            }
            if (!snapbackItem.isEmpty() && snapbackEnd != null) {
                float progress = Math.min(1f, (Util.getMillis() - snapbackTime) / 100f);
                int endX = overlay.snapbackCoordinate(snapbackEnd, true);
                int endY = overlay.snapbackCoordinate(snapbackEnd, false);
                gui.pose().pushPose();
                try {
                    gui.pose().translate(overlay.snapbackFraction(snapbackEnd, true) * progress,
                        overlay.snapbackFraction(snapbackEnd, false) * progress, 600f);
                    latticeui$sharedFloatingItem(gui, snapbackItem,
                        snapbackStartX + (int)((endX - snapbackStartX) * progress),
                        snapbackStartY + (int)((endY - snapbackStartY) * progress), null);
                } finally { gui.pose().popPose(); }
                if (progress >= 1f) snapbackItem = ItemStack.EMPTY;
            }
            }
        } finally { gui.pose().popPose(); }
        if (hoveredSlot != null && overlay.isBankSlot(hoveredSlot) && !overlay.suppressSlotTooltip()) renderTooltip(gui, x, y);
    }

    @Override public void latticeui$renderExternalSlots(GuiGraphics gui, int x, int y, float partialTick) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null) return;
        for (var slot : overlay.externalSlots()) {
            overlay.renderSlot(gui, slot, () -> renderSlot(gui, slot));
            if (overlay.slotHit(slot, x, y)) {
                hoveredSlot = slot;
                overlay.renderSlot(gui, slot, () -> renderSlotHighlight(gui, slot, x, y, partialTick));
            }
        }
    }

    @Inject(method = "findSlot", at = @At("HEAD"), cancellable = true)
    private void latticeui$externalHit(double x, double y, CallbackInfoReturnable<Slot> cir) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null) {
            var slot = overlay.externalSlotAt(x, y);
            if (slot != null) cir.setReturnValue(slot);
        }
    }

    // Shift-double-click candidate view only. The actual menu field is never assigned/replaced.
    @ModifyExpressionValue(method = "mouseReleased", at = @At(value = "FIELD",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;slots:Lnet/minecraft/core/NonNullList;"), require = 1, allow = 1)
    private NonNullList<Slot> latticeui$shiftCandidates(NonNullList<Slot> nativeSlots) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null) return nativeSlots;
        var view = NonNullList.<Slot>create(); view.addAll(nativeSlots); view.addAll(overlay.externalSlots());
        return view;
    }

    @WrapOperation(method = "mouseDragged", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean latticeui$deduplicateDrag(Set<Slot> selected, Object candidate, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && selected.stream().anyMatch(slot -> com.nullsora.latticeui.server.CarriedContainerAccess.sameStockCell(slot, (Slot)candidate))) return false;
        return original.call(selected, candidate);
    }

    @WrapOperation(method = {"mouseClicked", "mouseDragged"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/Util;getMillis()J"), require = 2, allow = 2)
    private long latticeui$gestureTime(Operation<Long> original) {
        var overlay = SharedOverlayHost.find(this);
        var time = overlay == null ? null : overlay.eventTime();
        return time == null ? original.call() : time;
    }

    @WrapOperation(method = {"mouseClicked", "mouseReleased"}, at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/InputConstants;isKeyDown(JI)Z"), require = 4, allow = 4)
    private boolean latticeui$gestureModifier(long window, int key, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        var shift = overlay == null ? null : overlay.eventShift();
        return shift == null || key != 340 && key != 344 ? original.call(window, key) : shift;
    }

    @WrapOperation(method = "mouseReleased", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;hasShiftDown()Z"), require = 1, allow = 1)
    private boolean latticeui$doubleClickModifier(Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        var shift = overlay == null ? null : overlay.eventShift();
        return shift == null ? original.call() : shift;
    }

    @WrapOperation(method = "keyPressed", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;hasControlDown()Z"), require = 1, allow = 1)
    private boolean latticeui$dropModifier(Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        var control = overlay == null ? null : overlay.eventControl();
        return control == null ? original.call() : control;
    }

    // Pinned native release tail (seventh isEmpty call), not its gesture decisions above.
    // Never clear click history against the pre-intent cursor. The FIFO settles this exact
    // tail after the release's generated commands, before the next press is replayed.
    @WrapOperation(method = "mouseReleased", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/item/ItemStack;isEmpty()Z", ordinal = 6), require = 1, allow = 1)
    private boolean latticeui$settledReleaseCursor(ItemStack carried, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        return overlay != null && overlay.deferReleaseCursorCheck() ? false : original.call(carried);
    }

    @Inject(method = "renderTooltip", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$hideCoveredTooltip(GuiGraphics gui, int x, int y, CallbackInfo ci) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.suppressSlotTooltip()) ci.cancel();
    }

    @WrapMethod(method = "render", require = 1, allow = 1)
    private void latticeui$render(GuiGraphics gui, int x, int y, float partialTick, Operation<Void> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay == null) { original.call(gui, x, y, partialTick); return; }
        overlay.nativeSurfaceRendered();
        if (!overlay.beginRender(partialTick)) { original.call(gui, x, y, partialTick); return; }
        try { original.call(gui, x, y, partialTick); }
        finally { overlay.endRender(); }
    }

    // Wrap the two actual native render-loop calls, not all renderSlot/highlight invocations globally.
    @WrapOperation(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderSlot(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;)V"), require = 1, allow = 1)
    private void latticeui$slot(AbstractContainerScreen<?> screen, GuiGraphics gui, Slot slot, Operation<Void> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay == null) original.call(screen, gui, slot);
        else overlay.renderSlot(gui, slot, () -> { original.call(screen, gui, slot); });
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderSlotHighlight(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/inventory/Slot;IIF)V"), require = 1, allow = 1)
    private void latticeui$highlight(AbstractContainerScreen<?> screen, GuiGraphics gui, Slot slot, int x, int y,
                                     float partialTick, Operation<Void> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay == null) original.call(screen, gui, slot, x, y, partialTick);
        else overlay.renderSlot(gui, slot, () -> { original.call(screen, gui, slot, x, y, partialTick); });
    }

    @Inject(method = "hasClickedOutside", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$insideModule(double x, double y, int left, int top, int button, CallbackInfoReturnable<Boolean> cir) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay != null && overlay.moduleAt(x, y)) cir.setReturnValue(false);
    }

    @Inject(method = "slotClicked", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$click(Slot slot, int slotId, int button, ClickType type, CallbackInfo ci) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay != null && overlay.slotClicked(slot, slotId, button, type)) ci.cancel();
    }

    @WrapMethod(method = "mouseClicked", require = 1, allow = 1)
    private boolean latticeui$mouseClicked(double x, double y, int button, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button) : overlay.nativeInput(() -> original.call(x, y, button));
    }

    @WrapMethod(method = "mouseDragged", require = 1, allow = 1)
    private boolean latticeui$mouseDragged(double x, double y, int button, double dx, double dy, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button, dx, dy) : overlay.nativeInput(() -> original.call(x, y, button, dx, dy));
    }

    @WrapMethod(method = "mouseReleased", require = 1, allow = 1)
    private boolean latticeui$mouseReleased(double x, double y, int button, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button) : overlay.nativeRelease(button, () -> original.call(x, y, button));
    }

    @WrapMethod(method = "keyPressed", require = 1, allow = 1)
    private boolean latticeui$keyPressed(int keyCode, int scanCode, int modifiers, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        Slot eventTarget = hoveredSlot;
        return overlay == null ? original.call(keyCode, scanCode, modifiers) : overlay.nativeInput(() -> {
            hoveredSlot = eventTarget;
            return original.call(keyCode, scanCode, modifiers);
        });
    }

    @Inject(method = {"onClose", "removed"}, at = @At("HEAD"), require = 2, allow = 2)
    private void latticeui$close(CallbackInfo ci) {
        SharedOverlayHost.removed((Screen)(Object)this);
    }
}
