package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.CarriedContainerSlots;
import com.nullsora.latticeui.server.FurnaceContainerAccess;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractFurnaceMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** FurnaceMenu inherits its native algorithm here; other cooking menus are not supported. */
@Mixin(AbstractFurnaceMenu.class)
public abstract class FurnaceCarriedContainerMixin implements CarriedContainerSlots, FurnaceContainerAccess {
    @Unique private final CarriedContainerAccess.MenuAccessController latticeui$carriedAccess =
            new CarriedContainerAccess.MenuAccessController();

    @Override public CarriedContainerAccess.MenuAccessController latticeui$carriedAccess() { return latticeui$carriedAccess; }
    @Override @Accessor("container") public abstract Container latticeui$furnaceContainer();

    @Inject(method = "<init>*", at = @At("RETURN"))
    private void latticeui$pinNativeSlots(CallbackInfo ci) {
        CarriedContainerAccess.pinNativeSlots((AbstractFurnaceMenu)(Object)this);
    }

    @Inject(method = "quickMoveStack", at = @At("HEAD"), cancellable = true)
    private void latticeui$bankShift(Player player, int index, CallbackInfoReturnable<ItemStack> cir) {
        AbstractFurnaceMenu menu = (AbstractFurnaceMenu)(Object)this;
        if (CarriedContainerAccess.hasAttachedSlots(menu) && index >= CarriedContainerAccess.nativeSlotCount(menu))
            cir.setReturnValue(CarriedContainerAccess.quickMoveFromContainer(menu, player, index));
        // Native indices keep the original 0..39 bounds, onQuickCraft/onTake and awards.
    }
}
