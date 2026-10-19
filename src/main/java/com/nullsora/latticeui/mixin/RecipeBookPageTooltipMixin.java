package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Preserve vanilla's visible-book, hovered-button and closed-recipe-overlay checks. */
@Mixin(RecipeBookPage.class)
public abstract class RecipeBookPageTooltipMixin {
    @WrapOperation(method = "renderTooltip(Lnet/minecraft/client/gui/GuiGraphics;II)V", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/GuiGraphics;renderComponentTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V"), require = 1, allow = 1)
    private void latticeui$pageTooltip(GuiGraphics gui, Font font, List<Component> lines, int x, int y, Operation<Void> original) {
        var screen = Minecraft.getInstance().screen;
        var host = screen == null ? null : SharedOverlayHost.find(screen);
        if (host == null) original.call(gui, font, lines, x, y);
        else host.queueNativeTooltip(lines, () -> original.call(gui, font, lines, x, y));
    }
}
