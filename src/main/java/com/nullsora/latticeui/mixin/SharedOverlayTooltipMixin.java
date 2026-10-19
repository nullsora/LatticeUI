package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.nullsora.latticeui.client.host.SharedOverlayHost;
import com.nullsora.latticeui.client.host.LatticeInventoryScreen;
import com.nullsora.latticeui.client.host.SharedOverlayTooltipAccess;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipPositioner;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.List;
import java.util.Set;
import java.util.Collections;
import java.util.IdentityHashMap;

/** Screen-level scope adapters: deferred tooltip and global event modifier helpers. */
@Mixin(Screen.class)
public abstract class SharedOverlayTooltipMixin implements SharedOverlayTooltipAccess {
    @Unique private final Set<List<FormattedCharSequence>> latticeui$retiredTooltips = Collections.newSetFromMap(new IdentityHashMap<>());

    @Override public void latticeui$discardSharedTooltip(List<FormattedCharSequence> tooltip) { latticeui$retiredTooltips.add(tooltip); }

    @Unique private static SharedOverlayHost latticeui$eventHost() {
        var screen = Minecraft.getInstance().screen;
        return screen == null ? null : SharedOverlayHost.find(screen);
    }
    // Covers native tab focus and widget select/copy/paste paths as well as container Q.
    // Outside the scoped replay these return null and every global helper stays vanilla.
    @Inject(method = "hasControlDown", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private static void latticeui$eventControl(CallbackInfoReturnable<Boolean> cir) {
        var host = latticeui$eventHost(); var value = host == null ? null : host.eventControl();
        if (value != null) cir.setReturnValue(value);
    }
    @Inject(method = "hasShiftDown", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private static void latticeui$eventShift(CallbackInfoReturnable<Boolean> cir) {
        var host = latticeui$eventHost(); var value = host == null ? null : host.eventShift();
        if (value != null) cir.setReturnValue(value);
    }
    @Inject(method = "hasAltDown", at = @At("HEAD"), cancellable = true, require = 1, allow = 1)
    private static void latticeui$eventAlt(CallbackInfoReturnable<Boolean> cir) {
        var host = latticeui$eventHost(); var value = host == null ? null : host.eventAlt();
        if (value != null) cir.setReturnValue(value);
    }

    @WrapOperation(method = "renderWithTooltip", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/gui/GuiGraphics;renderTooltip(Lnet/minecraft/client/gui/Font;Ljava/util/List;Lnet/minecraft/client/gui/screens/inventory/tooltip/ClientTooltipPositioner;II)V",
        ordinal = 0), require = 1, allow = 1)
    private void latticeui$tooltip(GuiGraphics gui, Font font, List<FormattedCharSequence> lines,
                                   ClientTooltipPositioner positioner, int x, int y, Operation<Void> original) {
        if (latticeui$retiredTooltips.contains(lines)) return;
        if ((Object)this instanceof LatticeInventoryScreen inventory) {
            inventory.renderDeferredTooltip(gui, lines, () -> original.call(gui, font, lines, positioner, x, y));
            return;
        }
        var host = SharedOverlayHost.find((Screen)(Object)this);
        if (host == null) original.call(gui, font, lines, positioner, x, y);
        else host.renderDeferredTooltip(gui, lines, () -> { original.call(gui, font, lines, positioner, x, y); });
    }

    @Inject(method = "renderWithTooltip", at = @At("RETURN"), require = 1, allow = 1)
    private void latticeui$tooltipFinished(GuiGraphics gui, int x, int y, float partialTick, CallbackInfo ci) {
        latticeui$retiredTooltips.clear();
    }
}
