package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.client.SharedOverlayHost;
import com.nullsora.latticeui.client.SharedOverlayTooltipAccess;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.List;
import java.util.Set;
import java.util.Collections;
import java.util.IdentityHashMap;

/** The final deferred-tooltip call lives on Screen, not AbstractContainerScreen. */
@Mixin(Screen.class)
public abstract class SharedOverlayTooltipMixin implements SharedOverlayTooltipAccess {
    @Unique private final Set<List<FormattedCharSequence>> latticeui$retiredTooltips = Collections.newSetFromMap(new IdentityHashMap<>());

    @Override public void latticeui$discardSharedTooltip(List<FormattedCharSequence> tooltip) { latticeui$retiredTooltips.add(tooltip); }

    @WrapOperation(method = "renderWithTooltip", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/GuiGraphics;renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;Lnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;II)V",
        ordinal = 0), require = 1, allow = 1)
    private void latticeui$tooltip(GuiGraphics gui, Font font, List<FormattedCharSequence> lines,
                                   ClientTooltipPositioner positioner, int x, int y, Operation<Void> original) {
        if (latticeui$retiredTooltips.contains(lines)) return;
        var host = SharedOverlayHost.find((Screen)(Object)this);
        if (host == null) original.call(gui, font, lines, positioner, x, y);
        else host.renderDeferredTooltip(gui, lines, () -> { original.call(gui, font, lines, positioner, x, y); });
    }

    @Inject(method = "renderWithTooltip", at = @At("RETURN"), require = 1, allow = 1)
    private void latticeui$tooltipFinished(GuiGraphics gui, int x, int y, float partialTick, CallbackInfo ci) {
        latticeui$retiredTooltips.clear();
    }
}
