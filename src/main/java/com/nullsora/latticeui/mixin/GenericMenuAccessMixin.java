package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import com.nullsora.latticeui.server.CarriedContainerSlots;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Lazily owned by the actual menu, not a global strong session registry. InventoryMenu overrides this bridge. */
@Mixin(AbstractContainerMenu.class)
public abstract class GenericMenuAccessMixin implements CarriedContainerSlots {
    @Unique private CarriedContainerAccess.MenuAccessController latticeui$genericAccess;
    @Override public CarriedContainerAccess.MenuAccessController latticeui$carriedAccess() {
        if (latticeui$genericAccess == null) latticeui$genericAccess = new CarriedContainerAccess.MenuAccessController();
        return latticeui$genericAccess;
    }
}
