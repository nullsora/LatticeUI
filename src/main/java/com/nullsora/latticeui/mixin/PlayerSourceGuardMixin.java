package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Native in-world hand swaps write the selected inventory cell without Inventory.setItem. */
@Mixin(Player.class)
public abstract class PlayerSourceGuardMixin {
    @Inject(method = "setItemSlot", at = @At("HEAD"))
    private void latticeui$beforeMainHandWrite(EquipmentSlot slot, ItemStack stack, CallbackInfo ci) {
        if (slot == EquipmentSlot.MAINHAND && (Object)this instanceof ServerPlayer server) {
            CarriedContainerAccess.beforeInventoryWrite(server, server.getInventory().selected, stack);
        }
    }
}
