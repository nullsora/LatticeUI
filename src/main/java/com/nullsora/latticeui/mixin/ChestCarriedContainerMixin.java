package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.CarriedContainerSlots;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Shared overlay banks on the exact vanilla ChestMenu native table only. */
@Mixin(ChestMenu.class)
public abstract class ChestCarriedContainerMixin implements CarriedContainerSlots {
    @Unique private final CarriedContainerAccess.MenuAccessController latticeui$carriedAccess =
            new CarriedContainerAccess.MenuAccessController();

    @Override public CarriedContainerAccess.MenuAccessController latticeui$carriedAccess() { return latticeui$carriedAccess; }

    @Inject(method = "<init>*", at = @At("RETURN"))
    private void latticeui$pinNativeSlots(CallbackInfo ci) {
        CarriedContainerAccess.pinNativeSlots((ChestMenu)(Object)this);
    }

    @Inject(method = "removed", at = @At("HEAD"))
    private void latticeui$close(Player player, CallbackInfo ci) {
        if (player instanceof ServerPlayer server)
            CarriedContainerAccess.closeHostMenu(server, (ChestMenu)(Object)this);
    }

    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void latticeui$bankShift(Player player, int index, CallbackInfoReturnable<ItemStack> cir) {
        ChestMenu menu = (ChestMenu)(Object)this;
        if (CarriedContainerAccess.hasAttachedSlots(menu) && index >= CarriedContainerAccess.nativeSlotCount(menu))
            cir.setReturnValue(CarriedContainerAccess.quickMoveFromContainer(menu, player, index));
    }

    // Vanilla chest -> player uses slots.size() as its upper bound. Preserve its code and
    // callbacks, but never let appended bank slots become a guessed Shift destination.
    @WrapOperation(method = "quickMoveStack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/NonNullList;size()I"), require = 1, allow = 1)
    private int latticeui$nativeShiftEnd(NonNullList<?> slots, Operation<Integer> original) {
        ChestMenu menu = (ChestMenu)(Object)this;
        return CarriedContainerAccess.hasAttachedSlots(menu) ? CarriedContainerAccess.nativeSlotCount(menu) : original.call(slots);
    }
}
