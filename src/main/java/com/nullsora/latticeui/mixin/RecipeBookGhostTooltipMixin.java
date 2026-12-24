package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Capture only vanilla's final matching ghost ingredient, with its native item tooltip. */
@Mixin(RecipeBookComponent.class)
public abstract class RecipeBookGhostTooltipMixin {
    // Both native recipe screens draw their book outside AbstractContainerScreen.render.
    // Preserve that draw, including on narrow screens, but not a covered button's hover.
    @WrapMethod(method = "render(Lnet/minecraft/client/gui/GuiGraphics;IIF)V", require = 1, allow = 1)
    private void latticeui$bookPointer(GuiGraphics gui, int x, int y, float partialTick, Operation<Void> original) {
        var screen = Minecraft.getInstance().screen;
        var host = screen == null ? null : SharedOverlayHost.find(screen);
        boolean covered = host != null && host.blocksNativeTooltip();
        original.call(gui, covered ? -10000 : x, covered ? -10000 : y, partialTick);
    }

    @WrapOperation(method = "renderGhostRecipeTooltip(Lnet/minecraft/client/gui/GuiGraphics;IIII)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/GuiGraphics;renderComponentTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;IILnet/minecraft/world/item/ItemStack;)V"), require = 1, allow = 1)
    private void latticeui$ghostTooltip(GuiGraphics gui, Font font, List<Component> lines, int x, int y, ItemStack stack, Operation<Void> original) {
        var screen = Minecraft.getInstance().screen;
        var host = screen == null ? null : SharedOverlayHost.find(screen);
        if (host == null) original.call(gui, font, lines, x, y, stack);
        else host.queueNativeTooltip(lines, () -> original.call(gui, font, lines, x, y, stack));
    }
}
