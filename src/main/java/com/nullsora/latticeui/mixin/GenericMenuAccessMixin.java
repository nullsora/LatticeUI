package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.shared.menu.MenuState;
import com.nullsora.latticeui.shared.menu.CarriedContainerSlots;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Lazily owned by the actual menu, not a global strong session registry. InventoryMenu overrides this bridge. */
@Mixin(AbstractContainerMenu.class)
public abstract class GenericMenuAccessMixin implements CarriedContainerSlots {
    @Unique private MenuState latticeui$genericAccess;
    @Override public MenuState latticeui$carriedAccess() {
        if (latticeui$genericAccess == null) latticeui$genericAccess = new MenuState();
        return latticeui$genericAccess;
    }
}
