package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.carried.NativeClickSettlement;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.core.NonNullList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.objectweb.asm.Opcodes;
import java.util.List;

@Mixin(AbstractContainerMenu.class)
public abstract class MenuClickGuardMixin {
    @Unique private List<Slot> latticeui$pickupAllSlots;

    // Fallback for direct base removed calls. ServerPlayer's pre-virtual close bridge
    // also covers overrides which never delegate to this method.
    @Inject(method = "removed", at = @At("HEAD"))
    private void latticeui$closePublicHost(Player player, CallbackInfo ci) {
        AbstractContainerMenu menu = (AbstractContainerMenu)(Object)this;
        if (!(menu instanceof net.minecraft.world.inventory.InventoryMenu) && player instanceof ServerPlayer server)
            CarriedContainerAccess.closeHostMenu(server, menu);
    }

    @WrapOperation(method = "removed", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;getCarried()Lnet/minecraft/world/item/ItemStack;"), require = 1, allow = 1)
    private ItemStack latticeui$settleCursorAfterDynamicClick(AbstractContainerMenu menu, Operation<ItemStack> original,
                                                              @Local(argsOnly = true) Player player) {
        var click = NativeClickSettlement.active(menu);
        return click != null && click.deferRemovedCursor(player) ? ItemStack.EMPTY : original.call(menu);
    }

    @Inject(method = "clicked", at = @At("HEAD"), cancellable = true)
    private void latticeui$guard(int slot, int button, ClickType type, Player player, CallbackInfo ci) {
        AbstractContainerMenu menu = (AbstractContainerMenu)(Object)this;
        if (CarriedContainerAccess.ownsInteractions(menu) && player instanceof ServerPlayer server
                && !CarriedContainerAccess.beforeClick(server, menu, slot, button, type)) ci.cancel();
    }

    @WrapOperation(method = "clicked", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;doClick(IILnet/minecraft/world/inventory/ClickType;Lnet/minecraft/world/entity/player/Player;)V"))
    private void latticeui$stableOperation(AbstractContainerMenu menu, int slot, int button, ClickType type,
                                         Player player, Operation<Void> original) {
        if (CarriedContainerAccess.ownsInteractions(menu)) {
            boolean server = player instanceof ServerPlayer;
            if (server) CarriedContainerAccess.beginOperation(menu);
            List<Slot> previous = latticeui$pickupAllSlots;
            try {
                var click = NativeClickSettlement.active(menu);
                latticeui$pickupAllSlots = type == ClickType.PICKUP_ALL && click != null
                        ? click.getCollectionCandidates() : null;
                original.call(menu, slot, button, type, player);
            } finally {
                latticeui$pickupAllSlots = previous;
                if (server) CarriedContainerAccess.endOperation(menu);
            }
        } else {
            original.call(menu, slot, button, type, player);
        }
    }

    // Pinned 1.21.1: get ordinal 0 is the clicked target and MUST keep its real index.
    // Only ordinal 1 is the scan candidate; both size calls are this branch's scan bounds.
    @WrapOperation(method = "doClick", slice = @Slice(from = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/ClickType;PICKUP_ALL:Lnet/minecraft/world/inventory/ClickType;",
            opcode = Opcodes.GETSTATIC)), at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/NonNullList;get(I)Ljava/lang/Object;", ordinal = 1), require = 1, allow = 1)
    private Object latticeui$collectCandidate(NonNullList<?> slots, int index, Operation<Object> original) {
        var candidates = latticeui$collectCandidates();
        return candidates == null ? original.call(slots, index) : candidates.get(index);
    }

    @WrapOperation(method = "doClick", slice = @Slice(from = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/ClickType;PICKUP_ALL:Lnet/minecraft/world/inventory/ClickType;",
            opcode = Opcodes.GETSTATIC)), at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/Slot;hasItem()Z", ordinal = 1), require = 1, allow = 1)
    private boolean latticeui$collectLiveCell(Slot slot, Operation<Boolean> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return (click == null || click.canScanCollectionCell(slot)) && original.call(slot);
    }

    @WrapOperation(method = "doClick", slice = @Slice(from = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/ClickType;PICKUP_ALL:Lnet/minecraft/world/inventory/ClickType;",
            opcode = Opcodes.GETSTATIC)), at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/AbstractContainerMenu;getCarried()Lnet/minecraft/world/item/ItemStack;"),
            require = 1, allow = 1)
    private ItemStack latticeui$captureCollectCursor(AbstractContainerMenu menu, Operation<ItemStack> original) {
        ItemStack cursor = original.call(menu);
        var click = NativeClickSettlement.active(menu);
        if (click != null) click.captureCollectionCursor(cursor);
        return cursor;
    }

    @WrapOperation(method = "doClick", slice = @Slice(from = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/ClickType;PICKUP_ALL:Lnet/minecraft/world/inventory/ClickType;",
            opcode = Opcodes.GETSTATIC)), at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/inventory/Slot;safeTake(IILnet/minecraft/world/entity/player/Player;)Lnet/minecraft/world/item/ItemStack;"),
            require = 1, allow = 1)
    private ItemStack latticeui$collectTake(Slot slot, int count, int limit, Player player, Operation<ItemStack> original) {
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return click == null ? original.call(slot, count, limit, player)
                : click.takeCollectionCell(slot, () -> original.call(slot, count, limit, player));
    }

    @WrapOperation(method = "doClick", slice = @Slice(from = @At(value = "FIELD",
            target = "Lnet/minecraft/world/inventory/ClickType;PICKUP_ALL:Lnet/minecraft/world/inventory/ClickType;",
            opcode = Opcodes.GETSTATIC)), at = @At(value = "INVOKE",
            target = "Lnet/minecraft/core/NonNullList;size()I"), require = 2, allow = 2)
    private int latticeui$collectSize(NonNullList<?> slots, Operation<Integer> original) {
        var candidates = latticeui$collectCandidates();
        return candidates == null ? original.call(slots) : candidates.size();
    }

    @Unique
    private List<Slot> latticeui$collectCandidates() {
        if (latticeui$pickupAllSlots != null) return latticeui$pickupAllSlots;
        var click = NativeClickSettlement.active((AbstractContainerMenu)(Object)this);
        return click == null ? null : click.getCollectionCandidates();
    }
}
