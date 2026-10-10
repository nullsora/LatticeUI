package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.CarriedContainerSlots;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(InventoryMenu.class)
public abstract class InventoryCarriedContainerMixin implements CarriedContainerSlots {
    @Unique private final CarriedContainerAccess.CarriedMenuSession latticeui$carriedAccess = new CarriedContainerAccess.CarriedMenuSession();

    @Override public CarriedContainerAccess.CarriedMenuSession latticeui$carriedAccess() { return latticeui$carriedAccess; }

    @Inject(method = "removed", at = @At("HEAD"))
    private void latticeui$closeCarriedContainer(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer server) CarriedContainerAccess.closeNativeMenu(server);
    }

    @Inject(method = "<init>", at = @At("RETURN"))
    private void latticeui$pinNativeTable(CallbackInfo ci) {
        CarriedContainerAccess.pinNativeSlots((InventoryMenu)(Object)this);
    }
}
