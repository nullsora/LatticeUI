package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.ShulkerAccess;
import com.nullsora.latticeui.server.ShulkerSlots;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.ShulkerBoxSlot;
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

    @Inject(method = "<init>", at = @At("TAIL"))
    private void latticeui$append(Inventory inventory, boolean active, Player owner, CallbackInfo ci) {
        for (int i = 0; i < ShulkerAccess.SLOT_COUNT; ++i) {
            ((MenuSlotAccess)(Object)this).latticeui$addSlot(new ShulkerBoxSlot(latticeui$box, i,
                8 + (i % 9) * 18, 18 + (i / 9) * 18));
        }
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void latticeui$close(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer) ShulkerAccess.closeMenu((InventoryMenu)(Object)this);
    }

    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void latticeui$shiftBoxToPlayer(Player player, int index, CallbackInfoReturnable<ItemStack> cir) {
        if (index >= ShulkerAccess.FIRST_SLOT && index < ShulkerAccess.FIRST_SLOT + ShulkerAccess.SLOT_COUNT) {
            InventoryMenu menu = (InventoryMenu)(Object)this;
            cir.setReturnValue(ShulkerAccess.quickMoveFromBox(menu, player, index));
        }
    }
}
