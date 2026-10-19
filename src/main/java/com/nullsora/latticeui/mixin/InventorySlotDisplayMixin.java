package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Display-coordinate adapters for the survival host and exact native shared hosts. */
@Mixin(AbstractContainerScreen.class)
public abstract class InventorySlotDisplayMixin {
    @Shadow private Slot snapbackEnd;
    @Shadow private long snapbackTime;

    @Invoker("renderFloatingItem")
    abstract void latticeui$renderFloatingItem(GuiGraphics graphics, ItemStack stack, int x, int y, String count);

    @WrapMethod(method = "findSlot(DD)Lnet/minecraft/world/inventory/Slot;", require = 1, allow = 1)
    private Slot latticeui$resolveTarget(double mouseX, double mouseY, Operation<Slot> original) {
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        return overlay == null ? original.call(mouseX, mouseY)
            : overlay.resolveSlotTarget(() -> original.call(mouseX, mouseY));
    }

    @Inject(method = "isHovering(Lnet/minecraft/world/inventory/Slot;DD)Z", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private void latticeui$slotHover(Slot slot, double mouseX, double mouseY, CallbackInfoReturnable<Boolean> cir) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            cir.setReturnValue(inventory.latticeuiSlotHit(slot, mouseX, mouseY));
        } else {
            var overlay = SharedOverlayHost.find((Screen)(Object)this);
            if (overlay != null) {
                var hit = overlay.slotHitOverride(slot, mouseX, mouseY);
                if (hit != null) cir.setReturnValue(hit);
            }
        }
    }

    @Redirect(method = "render", at = @At(value = "FIELD", target = "Lnet/minecraft/world/inventory/Slot;x:I"), require = 1, allow = 1)
    private int latticeui$snapbackX(Slot slot) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) return inventory.latticeuiSnapbackCoordinate(slot, true);
        // Shared hosts map snapback only in their final deferred pass. A non-deferred
        // (invalid/unowned) original render must retain its complete native coordinates.
        return slot.x;
    }

    @Redirect(method = "render", at = @At(value = "FIELD", target = "Lnet/minecraft/world/inventory/Slot;y:I"), require = 1, allow = 1)
    private int latticeui$snapbackY(Slot slot) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) return inventory.latticeuiSnapbackCoordinate(slot, false);
        return slot.y;
    }

    @Redirect(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", ordinal = 1), require = 1, allow = 1)
    private void latticeui$fractionalSnapback(AbstractContainerScreen<?> screen, GuiGraphics graphics, ItemStack stack, int x, int y, String count) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            if (inventory.deferNativeCursor()) return;
            float progress = Math.min(1f, (Util.getMillis() - this.snapbackTime) / 100f);
            graphics.pose().pushPose();
            try {
                graphics.pose().translate(inventory.latticeuiSnapbackFraction(this.snapbackEnd, true) * progress,
                    inventory.latticeuiSnapbackFraction(this.snapbackEnd, false) * progress, 0f);
                latticeui$renderFloatingItem(graphics, stack, x, y, count);
            } finally {
                graphics.pose().popPose();
            }
        } else {
            var overlay = SharedOverlayHost.find((Screen)(Object)this);
            if (overlay != null && overlay.deferNativeCursor()) return;
            // Invalid/relinquished/unproven hosts keep the entire original drawing path.
            latticeui$renderFloatingItem(graphics, stack, x, y, count);
        }
    }

    // Only proven hosts defer their original visual to the sole final channel.
    @Redirect(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", ordinal = 0), require = 1, allow = 1)
    private void latticeui$sharedCursor(AbstractContainerScreen<?> screen, GuiGraphics graphics, ItemStack stack, int x, int y, String count) {
        if ((Object)this instanceof LatticeInventoryScreen inventory && inventory.deferNativeCursor()) return;
        var overlay = SharedOverlayHost.find((Screen)(Object)this);
        if (overlay != null && overlay.deferNativeCursor()) return;
        latticeui$renderFloatingItem(graphics, stack, x, y, count);
    }
}
