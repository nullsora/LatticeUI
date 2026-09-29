package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.ShulkerAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** External inventory writes may bypass InventoryMenu.clicked; release authorization before those writes. */
@Mixin(Inventory.class)
public abstract class InventorySourceGuardMixin {
    @Shadow @Final public Player player;

    @Inject(method = "setItem", at = @At("HEAD"))
    private void latticeui$set(int index, ItemStack stack, CallbackInfo ci) {
        if (player instanceof ServerPlayer server) ShulkerAccess.beforeInventoryWrite(server, index, stack);
    }

    @Inject(method = "removeItem(II)Lnet/minecraft/world/item/ItemStack;", at = @At("HEAD"))
    private void latticeui$remove(int index, int amount, CallbackInfoReturnable<ItemStack> cir) {
        if (amount > 0 && player instanceof ServerPlayer server) ShulkerAccess.beforeInventoryRemoval(server, index);
    }

    @Inject(method = "removeItemNoUpdate", at = @At("HEAD"))
    private void latticeui$removeNoUpdate(int index, CallbackInfoReturnable<ItemStack> cir) {
        if (player instanceof ServerPlayer server) ShulkerAccess.beforeInventoryRemoval(server, index);
    }

    @Inject(method = "removeItem(Lnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
    private void latticeui$removeReference(ItemStack stack, CallbackInfo ci) {
        if (player instanceof ServerPlayer server) {
            int source = ShulkerAccess.source(server);
            if (source >= 0 && stack == server.getInventory().getItem(source))
                ShulkerAccess.beforeInventoryRemoval(server, -1);
        }
    }

    @Inject(method = "dropAll", at = @At("HEAD"))
    private void latticeui$dropAll(CallbackInfo ci) {
        if (player instanceof ServerPlayer server) ShulkerAccess.beforeInventoryRemoval(server, -1);
    }
}
