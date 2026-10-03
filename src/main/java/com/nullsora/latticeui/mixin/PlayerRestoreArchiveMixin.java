package com.nullsora.latticeui.mixin;

import com.nullsora.latticeui.server.CarriedContainerAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Entity serializes NeoForgeData before Player.addAdditionalSaveData; saving events are post-write. */
@Mixin(Entity.class)
public abstract class PlayerRestoreArchiveMixin {
    @Inject(method = "saveWithoutId", at = @At("HEAD"))
    private void latticeui$saveRestore(CompoundTag tag, CallbackInfoReturnable<CompoundTag> cir) {
        if ((Object)this instanceof ServerPlayer player) CarriedContainerAccess.saveNative(player);
    }

    @Inject(method = "load", at = @At("HEAD"))
    private void latticeui$beginRestoreLoad(CompoundTag tag, CallbackInfo ci) {
        if ((Object)this instanceof ServerPlayer player) CarriedContainerAccess.beginNativeLoad(player);
    }

    @Inject(method = "load", at = @At("RETURN"))
    private void latticeui$finishRestoreLoad(CompoundTag tag, CallbackInfo ci) {
        if ((Object)this instanceof ServerPlayer player) CarriedContainerAccess.finishNativeLoad(player);
    }
}
