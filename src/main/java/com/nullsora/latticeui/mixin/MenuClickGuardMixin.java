package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.ShulkerAccess;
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
                && !ShulkerAccess.beforeClick(server, slot, button, type)) ci.cancel();
    }
}
