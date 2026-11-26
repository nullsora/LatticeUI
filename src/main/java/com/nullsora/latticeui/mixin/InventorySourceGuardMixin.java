package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.shared.carried.CarriedLocations;
import com.nullsora.latticeui.shared.menu.GuardedCellList;
import net.minecraft.core.NonNullList;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The provider watches the real main inventory list rather than guessing which caller wrote it. */
@Mixin(Inventory.class)
public abstract class InventorySourceGuardMixin {
    @Shadow @Final public Player player;
    @Shadow @Final public NonNullList<ItemStack> items;
    @Shadow @Final public NonNullList<ItemStack> armor;
    @Shadow @Final public NonNullList<ItemStack> offhand;

    @SuppressWarnings("unchecked")
    @Inject(method = "<init>", at = @At("RETURN"))
    private void latticeui$guardMainInventory(CallbackInfo ci) {
        if (player instanceof ServerPlayer server && items instanceof GuardedCellList<?> mainGuard
                && armor instanceof GuardedCellList<?> armorGuard && offhand instanceof GuardedCellList<?> offhandGuard) {
            Inventory inventory = (Inventory)(Object)this;
            // These are destinations only. A vanilla F swap writes the offhand before clearing the origin.
            GuardedCellList.Guard<ItemStack> outsideMain = (index, replacement) -> {
                if (server.getInventory() == inventory) CarriedContainerAccess.beforeNonSourceWrite(server, replacement);
            };
            ((GuardedCellList<ItemStack>)armorGuard).latticeui$guard(outsideMain);
            ((GuardedCellList<ItemStack>)offhandGuard).latticeui$guard(outsideMain);
            ((GuardedCellList<ItemStack>)mainGuard).latticeui$guard((index, replacement) -> {
                if (server.getInventory() == inventory) {
                    CarriedContainerAccess.beforeSourceWrite(server, CarriedLocations.playerMain(index), replacement);
                }
            });
        }
    }

    // dropAll gives the stack to the world before it clears the cell.
    @Inject(method = "dropAll", at = @At("HEAD"))
    private void latticeui$beforeDropAll(CallbackInfo ci) {
        if (player instanceof ServerPlayer server && server.getInventory() == (Object)this) {
            for (int index = 0; index < items.size(); index++) {
                if (!items.get(index).isEmpty()) {
                    CarriedContainerAccess.beforeSourceWrite(server, CarriedLocations.playerMain(index), ItemStack.EMPTY);
                }
            }
        }
    }
}
