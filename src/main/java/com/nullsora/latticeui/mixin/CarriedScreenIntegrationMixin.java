package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.host.SharedOverlayHost;
import com.nullsora.latticeui.client.actions.carried.ClientDynamicSlot;
import com.nullsora.latticeui.client.rendering.UiLayers;
import com.nullsora.latticeui.shared.geometry.UiSurface;
import com.nullsora.latticeui.client.rendering.NativeUiPath;
import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.CarriedScreenAccess;
import com.nullsora.latticeui.client.session.NativeScreenLifecycle;
import com.nullsora.latticeui.client.session.VanillaInventoryNavigation;
import com.nullsora.latticeui.shared.menu.NativeMenuAccess;
import com.nullsora.latticeui.shared.menu.CarriedStorageDrag;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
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
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Set;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.core.NonNullList;

/** Thin native gesture/slot adapters for both carried hosts. */
@Mixin(AbstractContainerScreen.class)
public abstract class CarriedScreenIntegrationMixin extends Screen implements CarriedScreenAccess {
    protected CarriedScreenIntegrationMixin(Component title) { super(title); }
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
    @Shadow protected abstract List<Component> getTooltipFromContainerItem(ItemStack stack);
    @Shadow protected abstract void slotClicked(Slot slot, int slotId, int button, ClickType type);
    @Shadow public abstract void clearDraggingState();
    @Unique private Object latticeui$touchscreenGesture;
    @Unique private long latticeui$hoverGeneration;

    /** Explicit native root closure differs from removal for a child Screen or resize. */
    @Inject(method = "onClose()V", at = @At("HEAD"), require = 1, allow = 1)
    private void latticeui$vanillaInventoryClosed(CallbackInfo ci) {
        VanillaInventoryNavigation.explicitlyClosed(this);
    }
    @Invoker("renderFloatingItem")
    protected abstract void latticeui$sharedFloatingItem(GuiGraphics gui, ItemStack stack, int x, int y, String count);

    @Override public void latticeui$cancelSharedGesture() {
        latticeui$touchscreenGesture = null;
        latticeui$hoverGeneration++;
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
        latticeui$hoverGeneration++;
        clearFocus();
        setDragging(false);
        hoveredSlot = null;
    }
    @Override public void latticeui$clearSharedHover() { latticeui$hoverGeneration++; hoveredSlot = null; }
    @Override public void latticeui$sharedReleaseCursorSettled() {
        if (((AbstractContainerScreen<?>)(Object)this).getMenu().getCarried().isEmpty()) lastClickTime = 0L;
    }
    @Override public void latticeui$addSharedWidget(AbstractWidget widget) { addWidget(widget); }
    @Override public void latticeui$removeSharedWidget(AbstractWidget widget) {
        if (getFocused() == widget) { clearFocus(); setDragging(false); }
        removeWidget(widget);
    }
    @Override public boolean latticeui$sharedMayEnroll(Slot slot) {
        var menu = ((AbstractContainerScreen<?>)(Object)this).getMenu();
        var carried = menu.getCarried();
        return isQuickCrafting && !carried.isEmpty() && carried.getCount() > quickCraftSlots.size()
            && (latticeui$isCarriedStorage(slot) ? CarriedStorageDrag.canDistribute(slot, carried)
                : AbstractContainerMenu.canItemQuickReplace(slot, carried, true))
            && slot.mayPlace(carried) && menu.canDragTo(slot);
    }
    @Override public boolean latticeui$sharedEnrolled(Slot slot) { return isQuickCrafting && quickCraftSlots.contains(slot); }

    @Unique
    private static boolean latticeui$isCarriedStorage(Slot slot) {
        return slot instanceof ClientDynamicSlot dynamic && dynamic.getCarriedStorage();
    }

    @WrapOperation(method = {"mouseDragged", "renderSlot"}, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z"),
        require = 3, allow = 3)
    private boolean latticeui$previewCarriedDragEligibility(Slot slot, ItemStack cursor, boolean inSlot, Operation<Boolean> original) {
        return inSlot && latticeui$isCarriedStorage(slot) ? CarriedStorageDrag.canDistribute(slot, cursor) : original.call(slot, cursor, inSlot);
    }

    @WrapOperation(method = {"renderSlot", "recalculateQuickCraftRemaining"},
        at = @At(value = "INVOKE", target = "Ljava/lang/Math;min(II)I", ordinal = 0), require = 2, allow = 2)
    private int latticeui$previewCarriedDragLimit(int itemLimit, int slotLimit, Operation<Integer> original, @Local Slot slot) {
        return latticeui$isCarriedStorage(slot) ? slotLimit : original.call(itemLimit, slotLimit);
    }

    @WrapOperation(method = {"renderSlot", "recalculateQuickCraftRemaining"}, at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;getQuickCraftPlaceCount(Ljava/util/Set;ILnet/minecraft/world/item/ItemStack;)I"),
        require = 2, allow = 2)
    private int latticeui$boundedCarriedDragPreview(Set<Slot> cells, int type, ItemStack stack, Operation<Integer> original, @Local Slot slot) {
        int proposed = original.call(cells, type, stack);
        return latticeui$isCarriedStorage(slot) ? CarriedStorageDrag.additional(slot, stack, proposed) : proposed;
    }

    /** Sole final cursor channel for both hosts. Native routines, native cursor/gesture fields;
     * never a second inventory/cursor or a copy of the native Screen's body/widgets. */
    @Override public void latticeui$renderUiCursor(GuiGraphics gui, int x, int y) {
        var screen = (AbstractContainerScreen<?>)(Object)this;
        var overlay = SharedOverlayHost.find(screen);
        var inventory = (Object)this instanceof LatticeInventoryScreen host ? host : null;
        if (overlay == null && inventory == null) return;
        gui.flush();
        gui.pose().pushPose();
        try {
            gui.pose().translate(screen.getGuiLeft(), screen.getGuiTop(), 0f);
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
                    gui.pose().translate(inventory != null ? inventory.cursorFraction(true, x) : overlay.cursorFraction(true, x),
                        inventory != null ? inventory.cursorFraction(false, y) : overlay.cursorFraction(false, y), 0f);
                    final ItemStack cursorStack = stack;
                    final String cursorCount = count;
                    UiLayers.render(gui, UiSurface.CURSOR, NativeUiPath.FLOATING, () ->
                        latticeui$sharedFloatingItem(gui, cursorStack, x - screen.getGuiLeft() - 8,
                            y - screen.getGuiTop() - (draggingItem.isEmpty() ? 8 : 16), cursorCount));
                } finally { gui.pose().popPose(); }
            }
            if (!snapbackItem.isEmpty() && snapbackEnd != null) {
                float progress = Math.min(1f, (Util.getMillis() - snapbackTime) / 100f);
                int endX = inventory != null ? inventory.latticeuiSnapbackCoordinate(snapbackEnd, true) : overlay.snapbackCoordinate(snapbackEnd, true);
                int endY = inventory != null ? inventory.latticeuiSnapbackCoordinate(snapbackEnd, false) : overlay.snapbackCoordinate(snapbackEnd, false);
                gui.pose().pushPose();
                try {
                    gui.pose().translate((inventory != null ? inventory.latticeuiSnapbackFraction(snapbackEnd, true) : overlay.snapbackFraction(snapbackEnd, true)) * progress,
                        (inventory != null ? inventory.latticeuiSnapbackFraction(snapbackEnd, false) : overlay.snapbackFraction(snapbackEnd, false)) * progress, 0f);
                    UiLayers.render(gui, UiSurface.CURSOR, NativeUiPath.FLOATING, () -> latticeui$sharedFloatingItem(gui, snapbackItem,
                        snapbackStartX + (int)((endX - snapbackStartX) * progress),
                        snapbackStartY + (int)((endY - snapbackStartY) * progress), null));
                } finally { gui.pose().popPose(); }
                if (progress >= 1f) snapbackItem = ItemStack.EMPTY;
            }
        } finally { gui.pose().popPose(); }
    }

    @Override public void latticeui$renderExternalSlots(GuiGraphics gui, int x, int y, float partialTick, List<Slot> slots) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null) return;
        boolean hit = false;
        for (var slot : slots) {
            if (!slot.isActive()) continue;
            overlay.renderSlot(gui, slot, () -> renderSlot(gui, slot));
            if (overlay.slotHit(slot, x, y)) {
                hit = true;
                hoveredSlot = slot;
                overlay.renderSlotHighlight(gui, slot, () -> renderSlotHighlight(gui, slot, x, y, partialTick));
            }
        }
        if (hit && !overlay.suppressSlotTooltip()) renderTooltip(gui, x, y);
    }

    @Inject(method = "findSlot", at = @At("HEAD"), cancellable = true)
    private void latticeui$externalHit(double x, double y, CallbackInfoReturnable<Slot> cir) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            var slot = inventory.externalSlotAt(x, y);
            if (slot != null || inventory.hoverOwnsPointer(x, y)) cir.setReturnValue(slot);
            return;
        }
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null) {
            var slot = overlay.externalSlotAt(x, y);
            if (slot != null || overlay.moduleOwnsPointer(x, y)) cir.setReturnValue(slot);
        }
    }

    // Shift-double-click candidate view only. The actual menu field is never assigned/replaced.
    @ModifyExpressionValue(method = "mouseReleased", at = @At(value = "FIELD",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;slots:Lnet/minecraft/core/NonNullList;"), require = 1, allow = 1)
    private NonNullList<Slot> latticeui$shiftCandidates(NonNullList<Slot> nativeSlots) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            var view = NonNullList.<Slot>create(); view.addAll(nativeSlots); view.addAll(inventory.externalSlots());
            return view;
        }
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null) return nativeSlots;
        var view = NonNullList.<Slot>create(); view.addAll(nativeSlots); view.addAll(overlay.externalSlots());
        return view;
    }

    @WrapOperation(method = "mouseDragged", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean latticeui$deduplicateDrag(Set<Slot> selected, Object candidate, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        if ((overlay != null || (Object)this instanceof LatticeInventoryScreen) && selected.stream().anyMatch(slot -> NativeMenuAccess.sameStockCell(slot, (Slot)candidate))) return false;
        return original.call(selected, candidate);
    }

    @WrapOperation(method = {"mouseClicked", "mouseDragged"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/Util;getMillis()J"), require = 2, allow = 2)
    private long latticeui$gestureTime(Operation<Long> original) {
        var overlay = SharedOverlayHost.find(this);
        var time = (Object)this instanceof LatticeInventoryScreen inventory ? inventory.eventTime() : overlay == null ? null : overlay.eventTime();
        return time == null ? original.call() : time;
    }

    @WrapOperation(method = {"mouseClicked", "mouseReleased"}, at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/InputConstants;isKeyDown(JI)Z"), require = 4, allow = 4)
    private boolean latticeui$gestureModifier(long window, int key, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        var shift = (Object)this instanceof LatticeInventoryScreen inventory ? inventory.eventShift() : overlay == null ? null : overlay.eventShift();
        return shift == null || key != 340 && key != 344 ? original.call(window, key) : shift;
    }

    @WrapOperation(method = "mouseReleased", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;hasShiftDown()Z"), require = 1, allow = 1)
    private boolean latticeui$doubleClickModifier(Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        var shift = (Object)this instanceof LatticeInventoryScreen inventory ? inventory.eventShift() : overlay == null ? null : overlay.eventShift();
        return shift == null ? original.call() : shift;
    }

    @WrapOperation(method = "keyPressed", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;hasControlDown()Z"), require = 1, allow = 1)
    private boolean latticeui$dropModifier(Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find(this);
        var control = (Object)this instanceof LatticeInventoryScreen inventory ? inventory.eventControl() : overlay == null ? null : overlay.eventControl();
        return control == null ? original.call() : control;
    }

    // Pinned native release tail (seventh isEmpty call), not its gesture decisions above.
    // Never clear click history against the pre-intent cursor. The FIFO settles this exact
    // tail after the release's generated commands, before the next press is replayed.
    @WrapOperation(method = "mouseReleased", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/item/ItemStack;isEmpty()Z", ordinal = 6), require = 1, allow = 1)
    private boolean latticeui$settledReleaseCursor(ItemStack carried, Operation<Boolean> original) {
        if ((Object)this instanceof LatticeInventoryScreen inventory && inventory.deferReleaseCursorCheck()) return false;
        var overlay = SharedOverlayHost.find(this);
        return overlay != null && overlay.deferReleaseCursorCheck() ? false : original.call(carried);
    }

    // The second canItemQuickReplace is the touchscreen branch, not Shift-double-click.
    // This slice contains exactly its post-two-PICKUP getCarried, before clearDraggingState.
    // Cancel only here for Managed hosts; every gate/initial click above remains native.
    @Inject(method = "mouseReleased(DDI)Z", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;getCarried()Lnet/minecraft/world/item/ItemStack;"),
        slice = @Slice(from = @At(value = "INVOKE", ordinal = 1,
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z"),
            to = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;clearDraggingState()V")),
        cancellable = true, require = 1, allow = 1)
    private void latticeui$touchscreenRelease(double x, double y, int button, CallbackInfoReturnable<Boolean> cir) {
        var screen = (AbstractContainerScreen<?>)(Object)this;
        if (!NativeMenuAccess.ownsInteractions(screen.getMenu())) return;
        var inventory = (Object)this instanceof LatticeInventoryScreen host ? host : null;
        var overlay = inventory == null ? SharedOverlayHost.find(this) : null;
        if (inventory == null && overlay == null) return;
        Slot source = clickedSlot;
        int address = source.index;
        ItemStack gestureStack = draggingItem.copy();
        int startX = Mth.floor(x - screen.getGuiLeft());
        int startY = Mth.floor(y - screen.getGuiTop());
        Object gesture = new Object();
        BooleanSupplier valid = () -> latticeui$touchscreenGesture == gesture && source.index == address && source.isActive()
            && NativeMenuAccess.interactionSlot(screen.getMenu(), address) == source;
        Runnable returnSource = () -> slotClicked(source, address, button, ClickType.PICKUP);
        Consumer<Boolean> snapback = returning -> {
            if (returning) {
                snapbackStartX = startX;
                snapbackStartY = startY;
                snapbackEnd = source;
                snapbackItem = gestureStack;
                // Animation starts when the return is authoritative, not at an already
                // expired input timestamp. The continuation retains the input frame/time.
                snapbackTime = Util.getMillis();
            } else snapbackItem = ItemStack.EMPTY;
            latticeui$touchscreenGesture = null;
        };
        boolean deferred = inventory != null ? inventory.deferTouchscreenRelease(valid, returnSource, snapback)
            : overlay.deferTouchscreenRelease(valid, returnSource, snapback);
        if (!deferred) return;
        latticeui$touchscreenGesture = gesture;
        clearDraggingState();
        isQuickCrafting = false;
        // The early return also bypasses the native final click-history tail.
        if (inventory != null) inventory.deferReleaseCursorCheck();
        else overlay.deferReleaseCursorCheck();
        cir.setReturnValue(true);
    }

    @WrapMethod(method = "renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V", require = 1, allow = 1)
    private void latticeui$slotTooltip(GuiGraphics gui, int x, int y, Operation<Void> original) {
        Runnable draw = () -> original.call(gui, x, y);
        if (hoveredSlot instanceof ClientDynamicSlot slot && slot.hasAppearance()) {
            draw = () -> {
                var menu = ((AbstractContainerScreen<?>)(Object)this).getMenu();
                if (hoveredSlot == slot && slot.isActive() && menu.getCarried().isEmpty()) {
                    slot.renderDecoratedTooltip(gui, font, this::getTooltipFromContainerItem, x, y);
                }
            };
        }
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            inventory.queueSlotTooltip(hoveredSlot, draw);
            return;
        }
        var overlay = SharedOverlayHost.find(this);
        if (overlay == null) draw.run();
        else if (!overlay.suppressSlotTooltip()) overlay.queueSlotTooltip(hoveredSlot, draw);
    }

    // Only the display stack. Vanilla's later reads for quick-craft counts stay authoritative.
    @WrapOperation(method = "renderSlot", at = @At(value = "INVOKE", ordinal = 0,
        target = "Lnet/minecraft/world/inventory/Slot;getItem()Lnet/minecraft/world/item/ItemStack;"), require = 1, allow = 1)
    private ItemStack latticeui$slotAppearance(Slot slot, Operation<ItemStack> original) {
        ItemStack item = original.call(slot);
        return slot instanceof ClientDynamicSlot dynamic ? dynamic.displayStack(item) : item;
    }

    @WrapMethod(method = "render", require = 1, allow = 1)
    private void latticeui$render(GuiGraphics gui, int x, int y, float partialTick, Operation<Void> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay == null) { original.call(gui, x, y, partialTick); return; }
        if (!overlay.isPerformanceRecording()) {
            latticeui$renderWithOverlay(overlay, gui, x, y, partialTick, original);
            return;
        }
        overlay.measureNativeRender(() -> latticeui$renderWithOverlay(overlay, gui, x, y, partialTick, original));
    }

    @Unique
    private void latticeui$renderWithOverlay(SharedOverlayHost overlay, GuiGraphics gui, int x, int y, float partialTick, Operation<Void> original) {
        overlay.nativeSurfaceRendered();
        if (!overlay.beginRender(partialTick)) { original.call(gui, x, y, partialTick); return; }
        // Keep the real pointer for the host's own hit tests and sole Post cursor. Native
        // renderables must not acquire hover/highlight through a transparent window.
        boolean covered = overlay.blocksNativeTooltip();
        try { original.call(gui, covered ? -10000 : x, covered ? -10000 : y, partialTick); }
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
        else overlay.renderSlotHighlight(gui, slot, () -> { original.call(screen, gui, slot, x, y, partialTick); });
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
        var inventory = (Object)this instanceof LatticeInventoryScreen host ? host : null;
        var overlay = inventory != null ? null : SharedOverlayHost.find((Screen)(Object)this);
        if (inventory == null && overlay == null) return original.call(x, y, button);
        boolean hover = inventory != null ? inventory.hoverOwnsPointer(x, y) : overlay.moduleOwnsPointer(x, y);
        Slot eventTarget = inventory != null ? inventory.eventSlotAt(x, y, hoveredSlot) : overlay.eventSlotAt(x, y, hoveredSlot);
        BooleanSupplier nativePress = () -> {
            // A queued press on retired window stock must not click through to the
            // lower slot (or outside-drop) when its native callback finally runs.
            if (hover && (eventTarget == null || (inventory != null
                    ? inventory.eventSlotAt(x, y, null) : overlay.eventSlotAt(x, y, null)) != eventTarget)) {
                latticeui$cancelSharedGesture();
                return true;
            }
            return latticeui$withEventHover(eventTarget, () -> original.call(x, y, button));
        };
        return inventory != null ? inventory.nativePress(button, nativePress) : overlay.nativePress(button, nativePress);
    }

    // AbstractContainerScreen calls Screen's child widgets before resolving its native Slot.
    // A visible bank owns that target even when it overlaps the native body.
    @WrapOperation(method = "mouseClicked", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/Screen;mouseClicked(DDI)Z"), require = 1, allow = 1)
    // MixinExtras requires the target-class receiver for this INVOKESPECIAL super call.
    private boolean latticeui$nativeWidgets(AbstractContainerScreen<?> screen, double x, double y, int button, Operation<Boolean> original) {
        if ((Object)this instanceof LatticeInventoryScreen inventory && inventory.hoverOwnsPointer(x, y)) {
            clearFocus();
            setDragging(false);
            return false;
        }
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(screen, x, y, button)
            : overlay.nativeWidgetClick(x, y, () -> original.call(screen, x, y, button));
    }

    // NeoForge also dispatches Screen.mouseReleased before finishing the native slot
    // gesture. Do not release a covered child, but do settle quick craft and touchscreen.
    @WrapOperation(method = "mouseReleased", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/screens/Screen;mouseReleased(DDI)Z"), require = 1, allow = 1)
    private boolean latticeui$nativeWidgetRelease(AbstractContainerScreen<?> screen, double x, double y, int button, Operation<Boolean> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay == null || !overlay.moduleOwnsPointer(x, y)) return original.call(screen, x, y, button);
        setDragging(false);
        return false;
    }

    @Unique
    private boolean latticeui$withEventHover(Slot eventTarget, BooleanSupplier input) {
        Slot renderHover = hoveredSlot;
        long generation = latticeui$hoverGeneration;
        var menu = ((AbstractContainerScreen<?>)(Object)this).getMenu();
        // A bank address can be reused while this callback waits. Never adopt its new Slot.
        if (NativeMenuAccess.ownsInteractions(menu) && eventTarget != null &&
                (!eventTarget.isActive() || NativeMenuAccess.interactionSlot(menu, eventTarget.index) != eventTarget)) eventTarget = null;
        hoveredSlot = eventTarget;
        try { return input.getAsBoolean(); }
        finally { if (generation == latticeui$hoverGeneration) hoveredSlot = renderHover; }
    }

    @WrapMethod(method = "mouseDragged", require = 1, allow = 1)
    private boolean latticeui$mouseDragged(double x, double y, int button, double dx, double dy, Operation<Boolean> original) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) return inventory.nativeInput(() -> original.call(x, y, button, dx, dy));
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button, dx, dy) : overlay.nativeInput(() -> original.call(x, y, button, dx, dy));
    }

    @WrapMethod(method = "mouseReleased", require = 1, allow = 1)
    private boolean latticeui$mouseReleased(double x, double y, int button, Operation<Boolean> original) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) return inventory.nativeRelease(button, () -> original.call(x, y, button));
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(x, y, button) : overlay.nativeRelease(button, () -> original.call(x, y, button));
    }

    @WrapMethod(method = "keyPressed", require = 1, allow = 1)
    private boolean latticeui$keyPressed(int keyCode, int scanCode, int modifiers, Operation<Boolean> original) {
        var inventory = (Object)this instanceof LatticeInventoryScreen host ? host : null;
        var overlay = inventory != null ? null : SharedOverlayHost.find((Screen)(Object)this);
        if (inventory == null && overlay == null) return original.call(keyCode, scanCode, modifiers);
        Slot eventTarget = inventory != null ? inventory.eventSlotAtPointer(hoveredSlot) : overlay.eventSlotAtPointer(hoveredSlot);
        BooleanSupplier nativeKey = () -> latticeui$withEventHover(eventTarget, () -> original.call(keyCode, scanCode, modifiers));
        return inventory != null ? inventory.nativeInput(nativeKey) : overlay.nativeKeyInput(keyCode, scanCode, nativeKey);
    }

    @Inject(method = {"onClose", "removed"}, at = @At("HEAD"), require = 2, allow = 2)
    private void latticeui$close(CallbackInfo ci) {
        SharedOverlayHost.removed((Screen)(Object)this);
    }

    @WrapOperation(method = "removed()V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;removed(Lnet/minecraft/world/entity/player/Player;)V"),
        require = 1, allow = 1)
    private void latticeui$removeMenu(AbstractContainerMenu menu, Player player, Operation<Void> original) {
        // A native child or mode transition can replace only the Screen, not the actual Menu.
        if (!NativeScreenLifecycle.preservesMenuOnRemoval(this, menu, player)) original.call(menu, player);
    }
}
