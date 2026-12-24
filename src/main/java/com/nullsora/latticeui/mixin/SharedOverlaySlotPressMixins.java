package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.host.SharedOverlayHost;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.client.gui.screens.inventory.LoomScreen;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.gui.screens.inventory.StonecutterScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.inventory.LoomMenu;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.StonecutterMenu;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// These vanilla overrides act before AbstractContainerScreen can resolve the real slot.
// Enter the instrumented parent exactly once, not the virtual screen method or slotClicked.
// The scrollable screens clear their old drag latch on the NEXT press, not on release:
// keep that first write so a previous scrollbar drag cannot steal a new quick craft.
@Mixin(EnchantmentScreen.class)
abstract class SharedOverlayEnchantmentScreenMixin extends AbstractContainerScreen<EnchantmentMenu> {
    protected SharedOverlayEnchantmentScreenMixin(EnchantmentMenu menu, Inventory inventory, Component title) { super(menu, inventory, title); }

    @Inject(method = "mouseClicked(DDI)Z", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$slotPress(double x, double y, int button, CallbackInfoReturnable<Boolean> result) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.bankSlotAt(x, y)) result.setReturnValue(super.mouseClicked(x, y, button));
    }
}

@Mixin(StonecutterScreen.class)
abstract class SharedOverlayStonecutterScreenMixin extends AbstractContainerScreen<StonecutterMenu> {
    protected SharedOverlayStonecutterScreenMixin(StonecutterMenu menu, Inventory inventory, Component title) { super(menu, inventory, title); }

    @Inject(method = "mouseClicked(DDI)Z", at = @At(value = "FIELD",
        target = "Lnet/minecraft/client/gui/screens/inventory/StonecutterScreen;scrolling:Z",
        opcode = Opcodes.PUTFIELD, ordinal = 0, shift = At.Shift.AFTER), cancellable = true, require = 1, allow = 1)
    private void latticeui$slotPress(double x, double y, int button, CallbackInfoReturnable<Boolean> result) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.bankSlotAt(x, y)) result.setReturnValue(super.mouseClicked(x, y, button));
    }
}

@Mixin(LoomScreen.class)
abstract class SharedOverlayLoomScreenMixin extends AbstractContainerScreen<LoomMenu> {
    protected SharedOverlayLoomScreenMixin(LoomMenu menu, Inventory inventory, Component title) { super(menu, inventory, title); }

    @Inject(method = "mouseClicked(DDI)Z", at = @At(value = "FIELD",
        target = "Lnet/minecraft/client/gui/screens/inventory/LoomScreen;scrolling:Z",
        opcode = Opcodes.PUTFIELD, ordinal = 0, shift = At.Shift.AFTER), cancellable = true, require = 1, allow = 1)
    private void latticeui$slotPress(double x, double y, int button, CallbackInfoReturnable<Boolean> result) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.bankSlotAt(x, y)) result.setReturnValue(super.mouseClicked(x, y, button));
    }

    // Loom replaces the parent's outside test. Releasing on blank window space must not drop.
    @Inject(method = "hasClickedOutside(DDIII)Z", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$inside(double x, double y, int left, int top, int button, CallbackInfoReturnable<Boolean> result) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.moduleAt(x, y)) result.setReturnValue(false);
    }
}

@Mixin(MerchantScreen.class)
abstract class SharedOverlayMerchantScreenMixin extends AbstractContainerScreen<MerchantMenu> {
    protected SharedOverlayMerchantScreenMixin(MerchantMenu menu, Inventory inventory, Component title) { super(menu, inventory, title); }

    @Inject(method = "mouseClicked(DDI)Z", at = @At(value = "FIELD",
        target = "Lnet/minecraft/client/gui/screens/inventory/MerchantScreen;isDragging:Z",
        opcode = Opcodes.PUTFIELD, ordinal = 0, shift = At.Shift.AFTER), cancellable = true, require = 1, allow = 1)
    private void latticeui$slotPress(double x, double y, int button, CallbackInfoReturnable<Boolean> result) {
        var overlay = SharedOverlayHost.find(this);
        if (overlay != null && overlay.bankSlotAt(x, y)) result.setReturnValue(super.mouseClicked(x, y, button));
    }
}
