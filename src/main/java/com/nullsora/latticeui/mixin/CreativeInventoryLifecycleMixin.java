package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.client.actions.carried.CreativeSourceBaseline;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.inventory.ContainerListener;
import net.minecraft.world.inventory.InventoryMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(CreativeModeInventoryScreen.class)
public abstract class CreativeInventoryLifecycleMixin {
    @WrapOperation(method = "init()V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/inventory/InventoryMenu;addSlotListener(Lnet/minecraft/world/inventory/ContainerListener;)V"),
        require = 1, allow = 1)
    private void latticeui$baselineBeforeCreativeListener(InventoryMenu inventory, ContainerListener listener, Operation<Void> add) {
        CreativeSourceBaseline.attach(inventory, listener, () -> add.call(inventory, listener));
    }
}
