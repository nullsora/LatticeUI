package com.nullsora.latticeui.mixin;

import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerSynchronizer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AbstractContainerMenu.class)
public interface MenuSlotAccess {
    @Invoker("addSlot") Slot latticeui$addSlot(Slot slot);
    @Invoker("moveItemStackTo") boolean latticeui$moveItemStackTo(ItemStack stack, int start, int end, boolean reverse);
    @Invoker("resetQuickCraft") void latticeui$resetQuickCraft();
    @Accessor("synchronizer") ContainerSynchronizer latticeui$getSynchronizer();
    @Accessor("synchronizer") void latticeui$setSynchronizer(ContainerSynchronizer synchronizer);
}
