package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.nullsora.latticeui.server.carried.NativeClickSettlement;
import com.nullsora.latticeui.shared.menu.CarriedStorageDrag;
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
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        Slot slot = click == null ? null : click.resolveTarget(index);
        return slot == null ? original.call(table, index) : slot;
    }
    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;quickMoveStack(Lnet/minecraft/world/entity/player/Player;I)Lnet/minecraft/world/item/ItemStack;"), require = 2, allow = 2)
    private ItemStack latticeui$externalShift(AbstractContainerMenu menu, Player player, int index, Operation<ItemStack> original) {
        var click = NativeClickSettlement.active(menu);
        return click == null ? original.call(menu, player, index)
                : click.quickMove(index, player, () -> original.call(menu, player, index));
    }
    @WrapOperation(method = "doClick", at = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/Slot;index:I", opcode = Opcodes.GETFIELD), require = 1, allow = 1)
    private int latticeui$resolveSingleDragIndex(Slot slot, Operation<Integer> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        int index = original.call(slot);
        return click == null ? index : click.nativeIndex(slot, index);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;copy()Lnet/minecraft/world/item/ItemStack;"), require = 1, allow = 1)
    private ItemStack latticeui$beginMultiCellDrag(ItemStack cursor, Operation<ItemStack> original) {
        ItemStack allocation = original.call(cursor);
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        if (click != null) click.beginDrag(cursor, allocation);
        return allocation;
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z",
            ordinal = 0), require = 1, allow = 1)
    private boolean latticeui$qualifyCarriedStorageDrag(Slot slot, ItemStack cursor, boolean inSlot, Operation<Boolean> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return click != null && click.isCarriedStorage(slot)
            ? click.isSlotUsable(slot) && CarriedStorageDrag.canDistribute(slot, cursor)
            : original.call(slot, cursor, inSlot);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z",
            ordinal = 1), require = 1, allow = 1)
    private boolean latticeui$liveDragCell(Slot slot, ItemStack cursor, boolean inSlot, Operation<Boolean> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return (click == null || click.canContinueDrag(slot, cursor))
            && (click != null && click.isCarriedStorage(slot) ? CarriedStorageDrag.canDistribute(slot, cursor) : original.call(slot, cursor, inSlot));
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", target = "Ljava/lang/Math;min(II)I", ordinal = 0),
        require = 1, allow = 1)
    private int latticeui$carriedStorageLimit(int itemLimit, int slotLimit, Operation<Integer> original, @Local Slot slot) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return click != null && click.isCarriedStorage(slot) ? slotLimit : original.call(itemLimit, slotLimit);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;getQuickCraftPlaceCount(Ljava/util/Set;ILnet/minecraft/world/item/ItemStack;)I"),
        require = 1, allow = 1)
    private int latticeui$boundedCarriedDragCount(Set<Slot> cells, int type, ItemStack stack, Operation<Integer> original,
                                                @Local Slot slot) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        int proposed = original.call(cells, type, stack);
        return click != null && click.isCarriedStorage(slot) ? CarriedStorageDrag.additional(slot, stack, proposed) : proposed;
    }

    // This count only checks the original enrollment size; per-write spending uses the live cursor.
    @WrapOperation(method = "doClick", slice = @Slice(
            from = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;canItemQuickReplace(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Z)Z", ordinal = 1),
            to = @At(value = "INVOKE", target = "Lnet/minecraft/world/inventory/Slot;setByPlayer(Lnet/minecraft/world/item/ItemStack;)V", ordinal = 0)),
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;getCount()I", ordinal = 0), require = 1, allow = 1)
    private int latticeui$dragEnrollmentCount(ItemStack cursor, Operation<Integer> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        int count = original.call(cursor);
        return click == null ? count : click.dragEnrollmentCount(count);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/Slot;setByPlayer(Lnet/minecraft/world/item/ItemStack;)V", ordinal = 0),
            require = 1, allow = 1)
    private void latticeui$accountRealDragWrite(Slot slot, ItemStack proposed, Operation<Void> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        if (click == null) original.call(slot, proposed);
        else click.writeDragCell(slot, proposed, () -> original.call(slot, proposed));
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;setCarried(Lnet/minecraft/world/item/ItemStack;)V", ordinal = 0),
            require = 1, allow = 1)
    private void latticeui$realDragRemainder(AbstractContainerMenu menu, ItemStack proposed, Operation<Void> original) {
        var click = NativeClickSettlement.active(menu);
        original.call(menu, click == null ? proposed : click.dragRemainder(proposed));
    }

    @WrapOperation(method = "tryItemClickBehaviourOverride", at = @At(value = "INVOKE",
            target = "Lnet/neoforged/neoforge/common/CommonHooks;onItemStackedOn(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/entity/SlotAccess;)Z"),
            require = 1, allow = 1)
    private boolean latticeui$recheckAfterStackedOnEvent(ItemStack cursor, ItemStack clicked, Slot slot, ClickAction action,
                                                         Player player, SlotAccess carriedSlot, Operation<Boolean> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return click == null ? original.call(cursor, clicked, slot, action, player, carriedSlot)
                : click.handlePickupHook(slot, clicked, cursor, () -> original.call(cursor, clicked, slot, action, player, carriedSlot));
    }

    @WrapOperation(method = "tryItemClickBehaviourOverride", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;overrideStackedOnOther(Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/entity/player/Player;)Z"),
            require = 1, allow = 1)
    private boolean latticeui$recheckAfterStackedOnOther(ItemStack cursor, Slot slot, ClickAction action,
                                                        Player player, Operation<Boolean> original,
                                                        @Local(argsOnly = true, ordinal = 0) ItemStack clicked) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return click == null ? original.call(cursor, slot, action, player)
                : click.handlePickupHook(slot, clicked, cursor, () -> original.call(cursor, slot, action, player));
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;tryItemClickBehaviourOverride(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/inventory/ClickAction;Lnet/minecraft/world/inventory/Slot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z"),
            require = 1, allow = 1)
    private boolean latticeui$recheckBeforeVanillaPickup(AbstractContainerMenu menu, Player player, ClickAction action,
                                                        Slot slot, ItemStack clicked, ItemStack cursor, Operation<Boolean> original) {
        var click = NativeClickSettlement.active(menu);
        return click == null ? original.call(menu, player, action, slot, clicked, cursor)
                : click.handlePickupHook(slot, clicked, cursor, () -> original.call(menu, player, action, slot, clicked, cursor));
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/Slot;setChanged()V"), require = 1, allow = 1)
    private void latticeui$skipRetiredSlotNotification(Slot slot, Operation<Void> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        if (click == null || click.mayNotifyPickupSlot(slot)) original.call(slot);
    }

    @WrapOperation(method = "doClick", at = @At(value = "INVOKE", target = "Ljava/util/Set;add(Ljava/lang/Object;)Z"), require = 1, allow = 1)
    private boolean latticeui$realDragCandidate(Set<Slot> slots, Object candidate, Operation<Boolean> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return (click == null || click.canEnroll(slots, (Slot)candidate)) && original.call(slots, candidate);
    }
}
