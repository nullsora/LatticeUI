package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.CarriedContainerSlots;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(InventoryMenu.class)
public abstract class InventoryCarriedContainerMixin implements CarriedContainerSlots {
    @Unique private final CarriedContainerAccess.CarriedContainerInventory latticeui$carriedInventory = new CarriedContainerAccess.CarriedContainerInventory();

    @Override public CarriedContainerAccess.CarriedContainerInventory latticeui$carriedInventory() { return latticeui$carriedInventory; }

    @Inject(method = "removed", at = @At("HEAD"))
    private void latticeui$closeCarriedContainer(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer) CarriedContainerAccess.closeMenu((InventoryMenu)(Object)this);
    }

    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void latticeui$quickMoveFromCarriedContainer(Player player, int index, CallbackInfoReturnable<ItemStack> cir) {
        InventoryMenu menu = (InventoryMenu)(Object)this;
        if (index >= CarriedContainerAccess.FIRST_SLOT && index < CarriedContainerAccess.FIRST_SLOT + CarriedContainerAccess.SLOT_COUNT
                && CarriedContainerAccess.hasAttachedSlots(menu)) {
            cir.setReturnValue(CarriedContainerAccess.quickMoveFromContainer(menu, player, index));
        }
    }
}
