package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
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
        if (player instanceof ServerPlayer server) CarriedContainerAccess.beforeInventoryWrite(server, index, stack);
    }

    @Inject(method = "removeItem(II)Lnet/minecraft/world/item/ItemStack;", at = @At("HEAD"))
    private void latticeui$remove(int index, int amount, CallbackInfoReturnable<ItemStack> cir) {
        if (amount > 0 && player instanceof ServerPlayer server) CarriedContainerAccess.beforeInventoryRemoval(server, index);
    }

    @Inject(method = "removeItemNoUpdate", at = @At("HEAD"))
    private void latticeui$removeNoUpdate(int index, CallbackInfoReturnable<ItemStack> cir) {
        if (player instanceof ServerPlayer server) CarriedContainerAccess.beforeInventoryRemoval(server, index);
    }

    @Inject(method = "removeItem(Lnet/minecraft/world/item/ItemStack;)V", at = @At("HEAD"))
    private void latticeui$removeReference(ItemStack stack, CallbackInfo ci) {
        if (player instanceof ServerPlayer server) CarriedContainerAccess.beforeInventoryReferenceRemoval(server, stack);
    }

    // These native paths mutate the backing lists directly, bypassing setItem/removeItem.
    @Inject(method = "pickSlot", at = @At("HEAD"))
    private void latticeui$pickSlot(int index, CallbackInfo ci) {
        if (player instanceof ServerPlayer server) {
            CarriedContainerAccess.beforeInventoryRemoval(server, index);
            CarriedContainerAccess.beforeInventoryRemoval(server, ((Inventory)(Object)this).getSuitableHotbarSlot());
        }
    }

    @Inject(method = {"dropAll", "clearContent", "load"}, at = @At("HEAD"))
    private void latticeui$clearSources(CallbackInfo ci) {
        if (player instanceof ServerPlayer server) CarriedContainerAccess.beforeInventoryRemoval(server, -1);
    }
}
