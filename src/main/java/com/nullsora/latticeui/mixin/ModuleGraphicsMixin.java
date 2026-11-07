package com.nullsora.latticeui.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.nullsora.latticeui.client.rendering.extensions.ModuleGraphicsAccess;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(GuiGraphics.class)
public abstract class ModuleGraphicsMixin implements ModuleGraphicsAccess {
    @Unique private ScreenRectangle latticeui$clipFloor;
    @Unique private ScreenRectangle latticeui$currentScissor;
    @Shadow private void applyScissor(ScreenRectangle rectangle) { throw new AssertionError(); }

    @WrapMethod(method = "applyScissor")
    private void latticeui$clip(ScreenRectangle rectangle, Operation<Void> original) {
        ScreenRectangle effective = rectangle;
        if (latticeui$clipFloor != null) {
            effective = rectangle == null ? latticeui$clipFloor : latticeui$clipFloor.intersection(rectangle);
            if (effective == null) effective = ScreenRectangle.empty();
        }
        latticeui$currentScissor = effective;
        original.call(effective);
    }
    @Override public void latticeui$moduleClip(ScreenRectangle clip) {
        latticeui$clipFloor = clip;
        applyScissor(clip);
    }
    @Override public void latticeui$restoreScissor() { applyScissor(latticeui$currentScissor); }
    @Override public ScreenRectangle latticeui$currentScissor() { return latticeui$currentScissor; }
}
