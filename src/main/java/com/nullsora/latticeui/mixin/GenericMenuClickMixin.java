package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.core.NonNullList;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickAction;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.entity.SlotAccess;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import java.util.Set;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Slice;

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
    @WrapOperation(method = "doClick", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/Slot;index:I", opcode = Opcodes.GETFIELD), require = 1, allow = 1)
    private int latticeui$resolveSingleDragIndex(Slot slot, Operation<Integer> original) {
        return CarriedContainerAccess.operationSlotIndex((AbstractContainerMenu)(Object)this, slot, original.call(slot));
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;copy()Lnet/minecraft/world/item/ItemStack;"), require = 1, allow = 1)
    private ItemStack latticeui$beginMultiCellDrag(ItemStack cursor, Operation<ItemStack> original) {
        ItemStack allocation = original.call(cursor);
        CarriedContainerAccess.beginDynamicDrag((AbstractContainerMenu)(Object)this, cursor, allocation);
        return allocation;
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z",
            ordinal = 1), require = 1, allow = 1)
    private boolean latticeui$liveDragCell(Slot slot, ItemStack cursor, boolean inSlot, Operation<Boolean> original) {
        return CarriedContainerAccess.canContinueDynamicDrag((AbstractContainerMenu)(Object)this, slot, cursor)
                && original.call(slot, cursor, inSlot);
    }

    // This count only checks the original enrollment size; per-write spending uses the live cursor.
    @WrapOperation(method = "doClick", slice = @Slice(
            from = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z", ordinal = 1),
            to = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/Slot;setByPlayer(Lnet/minecraft/world/item/ItemStack;)V", ordinal = 0)),
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;getCount()I", ordinal = 0), require = 1, allow = 1)
    private int latticeui$dragEnrollmentCount(ItemStack cursor, Operation<Integer> original) {
        return CarriedContainerAccess.dynamicDragStartCount((AbstractContainerMenu)(Object)this, original.call(cursor));
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/Slot;setByPlayer(Lnet/minecraft/world/item/ItemStack;)V", ordinal = 0),
            require = 1, allow = 1)
    private void latticeui$accountRealDragWrite(Slot slot, ItemStack proposed, Operation<Void> original,
                                               @Local(argsOnly = true) Player player) {
        var menu = (AbstractContainerMenu)(Object)this;
        if (!CarriedContainerAccess.isDynamicDrag(menu)) {
            original.call(slot, proposed);
            return;
        }
        ItemStack planned = proposed.copy(); // setByPlayer may use or mutate its argument.
        ItemStack previous = CarriedContainerAccess.reserveDynamicDragWrite(menu, slot, planned);
        if (previous == null) return;
        boolean completed = false;
        try {
            original.call(slot, proposed);
            completed = true;
        } finally {
            if (!completed) CarriedContainerAccess.refundFailedDynamicDragWrite(menu, player, slot, planned, previous);
        }
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;setCarried(Lnet/minecraft/world/item/ItemStack;)V", ordinal = 0),
            require = 1, allow = 1)
    private void latticeui$realDragRemainder(AbstractContainerMenu menu, ItemStack proposed, Operation<Void> original) {
        original.call(menu, CarriedContainerAccess.isDynamicDrag(menu) ? menu.getCarried() : proposed);
    }

    @WrapOperation(method = "tryItemClickBehaviourOverride", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/common/CommonHooks;onItemStackedOn(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/SlotAccess;)Z"),
            require = 1, allow = 1)
    private boolean latticeui$recheckAfterStackedOnEvent(ItemStack cursor, ItemStack clicked, Slot slot, ClickAction action,
                                                         Player player, SlotAccess carriedSlot, Operation<Boolean> original) {
        var menu = (AbstractContainerMenu)(Object)this;
        if (!CarriedContainerAccess.isDynamicOperationSlot(menu, slot))
            return original.call(cursor, clicked, slot, action, player, carriedSlot);
        ItemStack expectedCursor = cursor.copy();
        ItemStack expectedClicked = clicked.copy();
        return original.call(cursor, clicked, slot, action, player, carriedSlot)
                || !CarriedContainerAccess.canContinueDynamicPickup(menu, slot, expectedClicked, expectedCursor);
    }

    @WrapOperation(method = "tryItemClickBehaviourOverride", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;overrideStackedOnOther(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;)Z"),
            require = 1, allow = 1)
    private boolean latticeui$recheckBeforeStackedOnOther(ItemStack cursor, Slot slot, ClickAction action,
                                                         Player player, Operation<Boolean> original,
                                                         @Local(argsOnly = true, ordinal = 0) ItemStack clicked) {
        var menu = (AbstractContainerMenu)(Object)this;
        if (!CarriedContainerAccess.isDynamicOperationSlot(menu, slot)) return original.call(cursor, slot, action, player);
        ItemStack expectedCursor = cursor.copy();
        ItemStack expectedClicked = clicked.copy();
        return original.call(cursor, slot, action, player)
                || !CarriedContainerAccess.canContinueDynamicPickup(menu, slot, expectedClicked, expectedCursor);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;tryItemClickBehaviourOverride(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z"),
            require = 1, allow = 1)
    private boolean latticeui$recheckBeforeVanillaPickup(AbstractContainerMenu menu, Player player, ClickAction action,
                                                        Slot slot, ItemStack clicked, ItemStack cursor, Operation<Boolean> original) {
        if (!CarriedContainerAccess.isDynamicOperationSlot(menu, slot)) return original.call(menu, player, action, slot, clicked, cursor);
        ItemStack expectedCursor = cursor.copy();
        ItemStack expectedClicked = clicked.copy();
        return original.call(menu, player, action, slot, clicked, cursor)
                || !CarriedContainerAccess.canContinueDynamicPickup(menu, slot, expectedClicked, expectedCursor);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/Slot;setChanged()V"), require = 1, allow = 1)
    private void latticeui$skipRetiredSlotNotification(Slot slot, Operation<Void> original) {
        if (CarriedContainerAccess.mayNotifyPickupSlot((AbstractContainerMenu)(Object)this, slot)) original.call(slot);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean latticeui$realDragCandidate(Set<Slot> slots, Object candidate, Operation<Boolean> original) {
        var menu = (AbstractContainerMenu)(Object)this;
        if (CarriedContainerAccess.authorizedOperationActive(menu)) {
            Slot incoming = (Slot)candidate;
            if (slots.stream().anyMatch(existing -> CarriedContainerAccess.sameStockCell(menu, existing, incoming))) return false;
        }
        return original.call(slots, candidate);
    }
}
