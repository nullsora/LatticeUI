package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.ShulkerAccess;
import com.nullsora.latticeui.server.ShulkerSlots;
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
public abstract class InventoryShulkerMixin implements ShulkerSlots {
    @Unique private final ShulkerAccess.ShulkerInventory latticeui$box = new ShulkerAccess.ShulkerInventory();

    @Override public ShulkerAccess.ShulkerInventory latticeui$boxInventory() { return latticeui$box; }

    @Inject(method = "removed", at = @At("HEAD"))
    private void latticeui$close(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer) ShulkerAccess.closeMenu((InventoryMenu)(Object)this);
    }

    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void latticeui$shiftBoxToPlayer(Player player, int index, CallbackInfoReturnable<ItemStack> cir) {
        InventoryMenu menu = (InventoryMenu)(Object)this;
        if (index >= ShulkerAccess.FIRST_SLOT && index < ShulkerAccess.FIRST_SLOT + ShulkerAccess.SLOT_COUNT
                && ShulkerAccess.hasAttachedSlots(menu)) {
            cir.setReturnValue(ShulkerAccess.quickMoveFromBox(menu, player, index));
        }
    }
}
