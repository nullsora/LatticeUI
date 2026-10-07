package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.core.NonNullList;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.InventoryMenu;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Pinned 1.21.1 individual doClick targets, never its candidate scan or the menu slots field. */
@Mixin(AbstractContainerMenu.class)
public abstract class GenericMenuClickMixin {
    @WrapOperation(method = "doClick", at = {
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 0),
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 1),
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 2),
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 3),
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 4),
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 5),
        @At(value = "INVOKE", target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 6)
    }, require = 7, allow = 7)
    private Object latticeui$externalTarget(NonNullList<?> table, int index, Operation<Object> original) {
        var menu = (AbstractContainerMenu)(Object)this;
        Slot slot = CarriedContainerAccess.operationTarget(menu, index);
        return slot == null ? original.call(table, index) : slot;
    }
    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;quickMoveStack(Lnet/minecraft/world/entity/player/Player;I)Lnet/minecraft/world/item/ItemStack;"), require = 2, allow = 2)
    private ItemStack latticeui$externalShift(AbstractContainerMenu menu, Player player, int index, Operation<ItemStack> original) {
        return CarriedContainerAccess.operationTarget(menu, index) == null ? original.call(menu, player, index)
            : CarriedContainerAccess.quickMoveFromContainer(menu, player, index);
    }
    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean latticeui$realDragCandidate(Set<Slot> slots, Object candidate, Operation<Boolean> original) {
        var menu = (AbstractContainerMenu)(Object)this;
        if (!(menu instanceof InventoryMenu) && CarriedContainerAccess.genericOperationActive(menu)) {
            Slot incoming = (Slot)candidate;
            if (slots.stream().anyMatch(existing -> CarriedContainerAccess.sameStockCell(existing, incoming))) return false;
        }
        return original.call(slots, candidate);
    }
}
