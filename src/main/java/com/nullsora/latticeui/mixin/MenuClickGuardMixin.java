package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.ClickType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(AbstractContainerMenu.class)
public abstract class MenuClickGuardMixin {
    @Inject(method = "clicked", at = @At("HEAD"), cancellable = true)
    private void latticeui$guard(int slot, int button, ClickType type, Player player, CallbackInfo ci) {
        if ((Object)this instanceof InventoryMenu && player instanceof ServerPlayer server
                && !CarriedContainerAccess.beforeClick(server, slot, button, type)) ci.cancel();
    }

    @WrapOperation(method = "clicked", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;doClick(IILnet/minecraft/world/inventory/ClickType;Lnet/minecraft/world/entity/player/Player;)V"))
    private void latticeui$stableOperation(AbstractContainerMenu menu, int slot, int button, ClickType type,
                                         Player player, Operation<Void> original) {
        if (menu instanceof InventoryMenu inventory && player instanceof ServerPlayer) {
            CarriedContainerAccess.beginOperation(inventory);
            try {
                original.call(menu, slot, button, type, player);
            } finally {
                CarriedContainerAccess.endOperation(inventory);
            }
        } else {
            original.call(menu, slot, button, type, player);
        }
    }
}
