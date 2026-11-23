package com.nullsora.latticeui.mixin;

import java.util.List;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.gui.screens.recipebook.RecipeBookTabButton;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read only the known vanilla recipe book geometry and search focus. */
@Mixin(RecipeBookComponent.class)
public interface RecipeBookProtectionAccess {
    @Accessor("width") int latticeui$bookWidth();
    @Accessor("height") int latticeui$bookHeight();
    @Accessor("xOffset") int latticeui$bookOffset();
    @Accessor("tabButtons") List<RecipeBookTabButton> latticeui$bookTabs();
    @Accessor("searchBox") EditBox latticeui$bookSearch();
}
