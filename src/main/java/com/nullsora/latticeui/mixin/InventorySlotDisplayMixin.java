package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.client.LatticeInventoryScreen;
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

/** Only the LatticeUI survival host substitutes the private vanilla slot hit path. */
@Mixin(AbstractContainerScreen.class)
public abstract class InventorySlotDisplayMixin {
    @Shadow private Slot snapbackEnd;
    @Shadow private long snapbackTime;

    @Invoker("renderFloatingItem")
    abstract void latticeui$renderFloatingItem(GuiGraphics graphics, ItemStack stack, int x, int y, String count);

    @Inject(method = "isHovering(Lnet/minecraft/world/inventory/Slot;DD)Z", at = @At("HEAD"), cancellable = true)
    private void latticeui$slotHover(Slot slot, double mouseX, double mouseY, CallbackInfoReturnable<Boolean> cir) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            cir.setReturnValue(inventory.latticeuiSlotHit(slot, mouseX, mouseY));
        }
    }

    @Redirect(method = "render", at = @At(value = "FIELD", target = "Lnet/minecraft/world/inventory/Slot;x:I"))
    private int latticeui$snapbackX(Slot slot) {
        return (Object)this instanceof LatticeInventoryScreen inventory ? inventory.latticeuiSnapbackCoordinate(slot, true) : slot.x;
    }

    @Redirect(method = "render", at = @At(value = "FIELD", target = "Lnet/minecraft/world/inventory/Slot;y:I"))
    private int latticeui$snapbackY(Slot slot) {
        return (Object)this instanceof LatticeInventoryScreen inventory ? inventory.latticeuiSnapbackCoordinate(slot, false) : slot.y;
    }

    @Redirect(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/screens/inventory/AbstractContainerScreen;renderFloatingItem(Lnet/minecraft/client/gui/GuiGraphics;Lnet/minecraft/world/item/ItemStack;IILjava/lang/String;)V", ordinal = 1))
    private void latticeui$fractionalSnapback(AbstractContainerScreen<?> screen, GuiGraphics graphics, ItemStack stack, int x, int y, String count) {
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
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
            latticeui$renderFloatingItem(graphics, stack, x, y, count);
        }
    }
}
